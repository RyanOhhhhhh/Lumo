"""Run on the host. Do not pass archive, NAS credentials or OAuth config to the worker."""
import argparse
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tarfile
import time

from cloud_backup import ROOT, STATE, inventory
from cloud_health import audit, publish


def trusted_keys(data):
    result = dict(data.get("verified_originals",{}))
    for digest,parts in data["objects"].items():
        if len(parts)==1:
            pack,label,_,checksum = parts[0]
            if checksum==digest and data["packs"][pack].get("sent") and label.startswith("media/"):
                result.setdefault(label[6:],digest)
    return result


def verified_sources(needed,archives,nas=None):
    """Yield only exact originals. Never extract a tar path into the filesystem."""
    remaining = dict(needed)
    def accepted(key,stream):
        n,digest = remaining[key]
        body = stream.read(n+1)
        if len(body)==n and hashlib.sha256(body).hexdigest()==digest:
            del remaining[key]
            return body

    if nas and nas.is_dir() and nas.resolve()==nas:
        for key in list(remaining):
            p = nas/key
            if not p.is_relative_to(nas) or p.resolve()!=p or not p.is_file():
                continue
            with p.open("rb") as f:
                body = accepted(key,f)
            if body:
                yield key,body
    for path in archives:
        if not remaining:
            break
        if path.is_symlink() or not path.is_file():
            continue
        try:
            with tarfile.open(path,"r|gz") as archive:
                for member in archive:
                    name = member.name.removeprefix("./")
                    if not name.startswith("media/") or not member.isfile():
                        continue
                    key = name[6:]
                    if key in remaining and member.size==remaining[key][0]:
                        body = accepted(key,archive.extractfile(member))
                        if body:
                            yield key,body
                            if not remaining:
                                return
        except (OSError,EOFError,tarfile.TarError):
            continue


def worker(rows,apply,source=None):
    script = Path(__file__).with_name("media_worker.py").read_text(encoding="utf8")
    command = ["docker","compose","exec","-T","api","python","-B","-c",script]
    request = json.dumps(dict(rows=rows,apply=apply,source=source is not None)).encode()+b"\n"
    proc = subprocess.run(command,cwd=STATE.parent,input=request+(source or b""),
                          stdout=subprocess.PIPE,check=True,timeout=3600)
    return json.loads(proc.stdout)


def wait_for_mount(mount, seconds, *, clock=time.monotonic, sleep=time.sleep):
    deadline = clock()+seconds
    while not mount.is_mount():
        if clock()>=deadline:
            return False
        sleep(0.25)
    return True


def run(apply,nas,wait_nas=0):
    idx = json.loads((ROOT/"whole/index.json").read_bytes())
    known = trusted_keys(idx)
    with closing(sqlite3.connect((STATE/"liuguang.db").as_uri()+"?mode=ro",uri=True)) as db:
        db.execute("BEGIN")
        inventory(db)
        rows = db.execute("SELECT id,user_id,original_key,display_key,thumb_key,byte_size FROM media").fetchall()
        keys = [k for r in rows for k in r[2:5]]
        keys += [k for k, in db.execute("SELECT avatar_key FROM users WHERE avatar_key IS NOT NULL")]
        if len(keys)!=len(set(keys)):
            raise ValueError("ambiguous keys")
    missing = {r[2]:r for r in rows if not (STATE/"media"/r[2]).exists() and r[2] in known
               and 0<r[5]<=64*1024*1024}
    if len(missing)>10:
        raise RuntimeError("mass loss protection")
    totals = dict(recovered=0,rebuilt=0,errors=0)
    if apply and missing:
        archives = sorted((STATE.parent/"backups").glob("lumo-backup-*.tar.gz"),reverse=True)
        needed = {k:(r[5],known[k]) for k,r in missing.items()}
        def recover(sources):
            for key,body in sources:
                result = worker([(missing[key],known[key])],True,body)
                for field in totals:
                    totals[field] += result[field]
                if result["recovered"]:
                    needed.pop(key,None)

        recover(verified_sources(needed,archives,nas))
        if needed and wait_nas:
            mount = Path("/mnt/lumo-nas")
            if wait_for_mount(mount,wait_nas):
                recover(verified_sources(needed,[],mount/"留光"/"照片"))
    result = worker([(r,known.get(r[2])) for r in rows],apply)
    for field in totals:
        totals[field] += result[field]
    report = audit()
    report.update(totals)
    report["invalid"] += result["bad"]
    report["failed"] = totals["errors"]!=0
    report["scanned"] = result["scanned"]
    return report


if __name__=="__main__":
    import fcntl
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply",action="store_true")
    parser.add_argument("--nas-photos",type=Path)
    parser.add_argument("--wait-nas",type=int,default=0)
    args = parser.parse_args()
    os.umask(0o077)
    with (ROOT/"lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        try:
            status = run(args.apply,args.nas_photos,args.wait_nas)
        except Exception as exc:
            if args.apply:
                publish("audit.json",dict(checked=int(time.time()),failed=True))
            raise SystemExit("repair failed: "+type(exc).__name__)
        if args.apply:
            publish("audit.json",status)
        print(json.dumps(status))
        if any(status[k] for k in ("failed","missing","invalid","orphan")):
            raise SystemExit(1)
