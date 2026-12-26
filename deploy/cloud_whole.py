"""v3: age over tar, independent database and media, immutable snapshots."""
import hashlib
import json
import os
import re
import time
import subprocess
import tarfile
import tempfile
from datetime import datetime
from pathlib import Path
from cloud_backup import atomic, snapshot
from cloud_delta import ZONE, sha, remote_sizes, retention

LIMIT = 64_000_000
# tar pads to 10240 bytes, age adds a header and 16 bytes per 64 KiB.
BUDGET = LIMIT - 40_000


def cost(n):
    return 512 + ((n+511)//512)*512


def batches(records, budget):
    group = []
    total = 0
    for item in records:
        n = cost(item[2])
        if group and total+n>budget:
            yield group
            group,total = [],0
        group.append(item)
        total += n
    if group:
        yield group


def media_hashes(paths,data,now):
    # Always read the DB. Recheck every media byte at least once per week.
    old = data.get("fingerprints",{})
    cache = {}
    hashes = {}
    hits = 0
    for name,path in paths.items():
        if not name.startswith("media/"):
            hashes[name] = sha(path)
            continue
        def stamp():
            stat = path.stat()
            return [stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtime_ns,stat.st_ctime_ns]
        before = stamp()
        entry = old.get(name)
        if (entry and entry["stat"]==before and 0<=now-entry["checked"]<7*86400
                and entry["digest"] in data["objects"]):
            hits += 1
        else:
            entry = dict(stat=before,checked=now,digest=sha(path))
            if before!=stamp():
                raise ValueError("media changed while hashing")
        hashes[name] = entry["digest"]
        cache[name] = entry
    data["fingerprints"] = cache
    print("media fingerprint hits",hits,"of",len(cache))
    return hashes


def build(state,root,pub,age,scratch,budget=BUDGET):
    root.mkdir(mode=0o700,exist_ok=True)
    index = root/"index.json"
    data = json.loads(index.read_bytes()) if index.exists() else dict(
        key=sha(pub),objects={},history=[],packs={},pending=[])
    if data["key"]!=sha(pub):
        raise ValueError("recipient changed")
    with tempfile.TemporaryDirectory(dir=scratch) as tmp:
        tmp = Path(tmp).resolve()
        db = tmp/"db"
        refs,counts = snapshot(state,db)
        paths = {"db/liuguang.db":db}
        for key,length in refs.items():
            p = state/"media"/key
            if p.resolve()!=p or not p.is_file() or not p.stat().st_size or (
                    length is not None and length!=p.stat().st_size):
                raise ValueError("missing media")
            paths["media/"+key] = p
        files = media_hashes(paths,data,int(time.time()))
        # Original keys are immutable. Refuse same-length corruption as well.
        originals = {k:files["media/"+k] for k,n in refs.items() if n is not None}
        prior = data.get("verified_originals",{})
        if any(k in prior and prior[k]!=digest for k,digest in originals.items()):
            raise ValueError("original digest mismatch")
        data["candidate_originals"] = originals
        version = hashlib.sha256(json.dumps(files,sort_keys=True).encode()).hexdigest()
        if data["history"] and data["history"][-1]["version"]==version:
            return data
        objects = data["objects"]
        sources = {digest:name for name,digest in files.items()}
        cap = (budget//512-1)*512

        def records(names):
            for digest in names:
                length = paths[sources[digest]].stat().st_size
                for start in range(0,length,cap):
                    yield digest,start,min(cap,length-start)

        def encrypt(src,suffix):
            dst = root/(os.urandom(16).hex()+suffix)
            with tempfile.TemporaryDirectory(dir=root) as folder:
                part = Path(folder)/"out"
                subprocess.run([age,"-R",pub,"-o",part,src],check=True)
                if part.stat().st_size>LIMIT:
                    raise ValueError("64 MB exceeded")
                part.replace(dst)
            return dict(file=dst.name,bytes=dst.stat().st_size,sha256=sha(dst))

        changed = set()
        def write(group):
            tarpath = tmp/"data.tar"
            with tarfile.open(tarpath,"w",format=tarfile.PAX_FORMAT) as archive:
                for digest,start,n in group:
                    name = sources[digest]
                    path = paths[name]
                    label = name if path.stat().st_size==n else name+".part-"+str(start)
                    entry = tarfile.TarInfo(label)
                    entry.size,entry.mode = n,0o600
                    with path.open("rb") as f:
                        f.seek(start)
                        archive.addfile(entry,f)
            meta = encrypt(tarpath,".age")
            data["packs"][meta["file"]] = meta
            with tarfile.open(tarpath) as archive:
                for (digest,start,n),member in zip(group,archive,strict=True):
                    if digest not in changed:
                        objects[digest] = []
                        changed.add(digest)
                    part_hash = hashlib.file_digest(archive.extractfile(member),"sha256").hexdigest()
                    objects[digest].append([meta["file"],member.name,n,part_hash])
                    if len(objects[digest])==1 and n==paths[sources[digest]].stat().st_size and part_hash!=digest:
                        raise ValueError("changed during backup")

        dbhash = files["db/liuguang.db"]
        if dbhash not in objects:
            for group in batches(records([dbhash]),budget):
                write(group)
        pending = data["pending"]
        if any(h not in sources for group in pending for h in group):
            pending.clear()

        def seal():
            if len(pending)>1:
                write(list(records(h for group in pending for h in group)))
            pending.clear()

        fresh = [h for h in sources if h not in objects]
        for group in batches(records(fresh),budget):
            full = sum(cost(n) for h,offset,n in group)
            prev = sum(cost(paths[sources[h]].stat().st_size) for g in pending for h in g)
            split = any(n!=paths[sources[h]].stat().st_size for h,offset,n in group)
            if split or prev+full>budget:
                seal()
            if not split and pending and prev+full==budget:
                pending.append([h for h,offset,n in group])
                seal()
            else:
                write(group)
                if not split and full<budget:
                    pending.append([h for h,offset,n in group])
        for h in changed:
            if sha(paths[sources[h]])!=h:
                raise ValueError("changed during backup")
        stamp = datetime.now(ZONE).isoformat()
        manifest = tmp/"manifest"
        mapping = {h:objects[h] for h in sources}
        manifest.write_text(json.dumps(dict(format=3,time=stamp,counts=counts,files=files,objects=mapping)))
        meta = encrypt(manifest,".snapshot.age")
        used = sorted({part[0] for parts in mapping.values() for part in parts})
        data["history"].append(dict(**meta,time=stamp,version=version,refs=used))
        atomic(index,data)
        return data


def retire_cache(root, data, previous, now):
    """Only evict known, confirmed local ciphertext after a seven-day grace period."""
    live = set(data["packs"]) | {s["file"] for s in data["history"]}
    pending = data.setdefault("retired", {})
    for obj in previous:
        if obj.get("sent") and obj["file"] not in live:
            pending.setdefault(obj["file"], dict(at=now, digest=obj["sha256"]))
    for name, info in list(pending.items()):
        if name in live:
            del pending[name]
            continue
        if now-info["at"] < 7*86400 or not re.fullmatch(r"[a-f0-9]{32}(?:\.snapshot)?\.age",name):
            continue
        path = root/name
        if path.is_symlink():
            continue
        if path.exists():
            if not path.is_file() or sha(path)!=info["digest"]:
                continue
            path.unlink()
        del pending[name]


def sync(root,data,cfg,send):
    items = [*data["packs"].values(),*data["history"]]
    sizes = remote_sizes(cfg)
    for item in items:
        name = item["file"]
        if sizes.get(name)!=item["bytes"]:
            if sha(root/name)!=item["sha256"]:
                raise ValueError("bad local backup")
            send(root/name,item)
    sizes = remote_sizes(cfg)
    if any(sizes.get(i["file"])!=i["bytes"] for i in items):
        raise ValueError("missing remote backup")
    for item in items:
        item["sent"] = True
    data["history"] = retention(data["history"])
    live = {k for entry in data["history"] for k in entry["refs"]}
    data["packs"] = {k:p for k,p in data["packs"].items() if k in live}
    data["objects"] = {h:v for h,v in data["objects"].items() if all(p[0] in live for p in v)}
    from cloud_space import track
    track(data,items,sizes,int(time.time()))
    retire_cache(root,data,items,int(time.time()))
    if "candidate_originals" in data:
        data["verified_originals"] = data.pop("candidate_originals")
    atomic(root/"index.json",data)
