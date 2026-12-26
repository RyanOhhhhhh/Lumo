"""Content indexed, independently restorable age snapshots."""
import hashlib
import json
import os
import subprocess
import sys
import tempfile
from datetime import datetime, timezone, timedelta
from pathlib import Path
from cloud_backup import ROOT, CONFIG, STATE, AGE, atomic, snapshot

ZONE = timezone(timedelta(hours=8))


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def retention(history):
    seen = set()
    keep = []
    now = datetime.now(ZONE)
    for item in reversed(history):
        t = datetime.fromisoformat(item["time"]).astimezone(ZONE)
        buckets = [("year", t.year)]
        if (now.year-t.year)*12+now.month-t.month < 12:
            buckets.append(("month", t.year, t.month))
        if (now.date()-t.date()).days < 84:
            buckets.append(("week", *t.isocalendar()[:2]))
        if (now.date()-t.date()).days < 30:
            buckets.append(("day", t.date()))
        if set(buckets)-seen:
            keep.append(item)
            seen.update(buckets)
    return keep[::-1]


def build(state, root, pub, age, scratch):
    root.mkdir(exist_ok=True, mode=0o700)
    index = root/"index.json"
    data = json.loads(index.read_bytes()) if index.exists() else dict(objects={},history=[],key=sha(pub))
    if data["key"] != sha(pub):
        raise ValueError("recipient changed")
    objects = data["objects"]

    def encrypt(source, suffix):
        path = root/(os.urandom(16).hex()+suffix)
        with tempfile.TemporaryDirectory(dir=root) as temp:
            tmp = Path(temp)/"cipher"
            subprocess.run([age,"-R",pub,"-o",tmp,source],check=True)
            tmp.replace(path)
        return dict(file=path.name,sha256=sha(path),bytes=path.stat().st_size)

    with tempfile.TemporaryDirectory(dir=scratch) as tmp:
        db = Path(tmp)/"db"
        refs, counts = snapshot(state,db)
        files = {}
        for name,path,size in [("db/liuguang.db",db,None)]+[
                ("media/"+k,state/"media"/k,v) for k,v in sorted(refs.items())]:
            if path.resolve()!=path or not path.is_file():
                raise ValueError("unsafe source")
            stat = path.stat()
            if not stat.st_size or size is not None and stat.st_size!=size:
                raise ValueError("bad size")
            digest = sha(path)
            if digest not in objects:
                objects[digest] = encrypt(path,".age")
            after = path.stat()
            if (stat.st_ino,stat.st_size,stat.st_mtime_ns)!=(after.st_ino,after.st_size,after.st_mtime_ns):
                raise ValueError("source changed")
            files[name] = [digest,objects[digest]["file"]]
        version = hashlib.sha256(json.dumps(files,sort_keys=True).encode()).hexdigest()
        history = data["history"]
        if not history or history[-1]["version"]!=version:
            stamp = datetime.now(ZONE).isoformat()
            manifest = Path(tmp)/"manifest"
            manifest.write_text(json.dumps(dict(time=stamp,files=files,counts=counts)))
            history.append(dict(time=stamp,version=version,refs=sorted({v[0] for v in files.values()}),
                                **encrypt(manifest,".snapshot.age")))
            atomic(index,data)
    return data


def remote_sizes(cfg):
    from cloud_baidu import API, call, credentials
    auth = credentials(cfg)
    sizes = {}
    offset = 0
    while True:
        page = call(API,dict(method="list",access_token=auth["token"],dir="/apps/"+auth["app"],
                             start=offset,limit=1000,order="name"))["list"]
        if not page:
            return sizes
        for row in page:
            name = row["server_filename"]
            if name in sizes:
                raise ValueError("duplicate remote listing")
            sizes[name] = int(row["size"])
        offset += len(page)


def sync(root,data,send,cfg=None):
    index = root/"index.json"
    objects = data["objects"]
    from cloud_pack import plan
    packs = plan(root,data) if cfg else list(objects.values())
    items = [*packs,*data["history"]]
    if cfg and any(i.get("sent") for i in items):
        sizes = remote_sizes(cfg)
        for item in items:
            if sizes.get(item["file"])!=item["bytes"]:
                item["sent"] = False
    for item in items:
        if sha(root/item["file"])!=item["sha256"]:
            raise ValueError("local integrity")
        if not item.get("sent"):
            send(root/item["file"],item)
            item["sent"] = True
            atomic(index,data)
    if cfg:
        sizes = remote_sizes(cfg)
        if any(sizes.get(i["file"])!=i["bytes"] for i in items):
            raise ValueError("incomplete remote")
    kept = retention(data["history"])
    needed = {h for s in kept for h in s["refs"]}
    if cfg:
        live = {objects[h]["file"] for h in needed}
        for pack in packs[:]:
            names = {name[:36] for name,n in pack["entries"]}
            if names & live:
                if not pack["sealed"]:
                    needed.update(h for h,o in objects.items() if o["file"] in names)
            else:
                packs.remove(pack)
                data.setdefault("retired",[]).append(pack["file"])
    stale = [s for s in data["history"] if s not in kept]
    stale += [obj for h,obj in objects.items() if h not in needed]
    plan = root/"cleanup-plan.json"
    pending = json.loads(plan.read_bytes()) if plan.exists() else []
    atomic(plan,sorted(set(pending+[s["file"] for s in stale])))
    data["history"] = kept
    data["objects"] = {h:objects[h] for h in needed}
    atomic(index,data)
    # Keep remote history intact. Evict only obsolete confirmed local cache.
    for s in stale:
        path = root/s["file"]
        if path.parent==root and path.suffix==".age" and path.is_file() and sha(path)==s["sha256"]:
            path.unlink()


class ReportedFailure(Exception):
    """The current failure was recorded while holding the backup lock."""


def run(prepare=False):
    import fcntl
    from cloud_baidu import upload, credentials
    from cloud_health import record
    cfg = CONFIG/"baidu.json"
    pub = CONFIG/"recipient.txt"
    import cloud_whole
    root = ROOT/"whole"
    with (ROOT/"lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        stage = "recipient"
        try:
            if sha(pub)!=(CONFIG/"recipient.sha256").read_text().strip():
                raise ValueError("wrong recipient")
            if not prepare:
                stage = "authorization"
                credentials(cfg)
            stage = "archive"
            data = cloud_whole.build(STATE,root,pub,AGE,"/dev/shm")
            print("objects",len(data["objects"]),"versions",len(data["history"]))
            if prepare:
                return
            stage = "sync"
            cloud_whole.sync(root,data,cfg,lambda path,item:upload(cfg,path,item))
            stage = "report"
            (ROOT/"FAILED").unlink(missing_ok=True)
            record(True,data)
            print("upload confirmed")
        except Exception as exc:
            if prepare:
                raise
            record(False, stage=stage)
            raise ReportedFailure(stage) from exc


if __name__=="__main__":
    os.umask(0o077)
    try:
        run(prepare=sys.argv[1:]==["prepare"])
    except Exception as exc:
        detail = type(exc).__name__
        if isinstance(exc, ReportedFailure):
            detail = str(exc)+" "+type(exc.__cause__).__name__
        elif sys.argv[1:] != ["prepare"]:
            from cloud_health import record
            record(False)
        error = datetime.now(ZONE).isoformat()+" "+detail
        (ROOT/"FAILED").write_text(error)
        subprocess.run(["logger","-p","user.err","-t","lumo-backup",error])
        subprocess.run(["wall","Lumo backup failed: "+error],check=False)
        print(error,file=sys.stderr)
        sys.exit(1)
