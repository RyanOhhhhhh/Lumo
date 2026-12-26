"""Stored ZIP containers of age ciphertext. No private key on the writer."""
import hashlib
import os
import re
import tempfile
import zipfile
from pathlib import Path

LIMIT = 64_000_000
HEADER = b"age-encryption.org/v1\n"
NAME = re.compile(r"([a-f0-9]{32}\.age)(?:\.(\d{8})-(\d{8}))?")


def size(entries):
    # Stored ZIP, ASCII names, no descriptors, extras or comments.
    return 22 + sum(76+2*len(name)+length for name,length in entries)


def validate(path):
    if path.stat().st_size > LIMIT:
        raise ValueError("oversize")
    with zipfile.ZipFile(path) as z:
        for member in z.infolist():
            m = NAME.fullmatch(member.filename)
            if not m or member.compress_type or member.file_size > LIMIT:
                raise ValueError("unexpected member")
            if not m[2] or int(m[2])==0:
                with z.open(member) as stream:
                    if stream.read(len(HEADER))!=HEADER:
                        raise ValueError("not ciphertext")
        if z.testzip() is not None:
            raise ValueError("bad container")


def groups(items,limit):
    current = []
    for obj in items:
        name,n = obj["file"],obj["bytes"]
        if size([*current,(name,n)])>limit and current:
            yield current
            current = []
        if size([(name,n)])>limit:
            cap = limit-size([(name+".00000000-00000000",0)])
            count = (n+cap-1)//cap
            for i in range(count):
                yield [(f"{name}.{i:08}-{count:08}",min(cap,n-cap*i))]
        else:
            current.append((name,n))
    if current:
        yield current


def plan(root,data,limit=LIMIT):
    from cloud_backup import atomic
    from cloud_delta import sha
    packs = data.setdefault("packs",[])
    objects = {o["file"]:o for o in data["objects"].values()}
    known = {name[:36] for p in packs for name,n in p["entries"]}
    new = [o for k,o in objects.items() if k not in known]
    for obj in new:
        if sha(root/obj["file"])!=obj["sha256"]:
            raise ValueError("bad local object")
    pending = [p for p in packs if not p["sealed"]]
    offsets = {}

    def make(entries, sealed):
        target = root/(os.urandom(16).hex()+".pack.zip")
        with tempfile.TemporaryDirectory(dir=root) as tmp:
            path = Path(tmp)/"data"
            with zipfile.ZipFile(path,"w") as z:
                for name,n in entries:
                    original = name[:36]
                    with (root/original).open("rb") as f:
                        f.seek(offsets.get(original,0))
                        body = f.read(n)
                    if len(body)!=n:
                        raise ValueError("short read")
                    if name!=original:
                        offsets[original] = offsets.get(original,0)+n
                    elif hashlib.sha256(body).hexdigest()!=objects[original]["sha256"]:
                        raise ValueError("content changed")
                    z.writestr(zipfile.ZipInfo(name),body)
            if path.stat().st_size!=size(entries) or size(entries)>limit or len(entries)>65535:
                raise ValueError("container size")
            validate(path)
            path.replace(target)
        return dict(file=target.name,bytes=size(entries),sha256=sha(target),entries=entries,sealed=sealed)

    def seal_pending():
        if len(pending)==1:
            pending[0]["sealed"] = True
        elif pending:
            merged = make([e for p in pending for e in p["entries"]],True)
            for p in pending:
                packs.remove(p)
                data.setdefault("retired",[]).append(p["file"])
            packs.append(merged)
        pending.clear()

    for entries in groups(new,limit):
        combined = [e for p in pending for e in p["entries"]]+entries
        split = len(entries[0][0])>36
        if split or size(combined)>limit or len(combined)>65535:
            seal_pending()
            combined = entries
        if not split and size(combined)==limit and pending:
            for p in pending:
                packs.remove(p)
                data.setdefault("retired",[]).append(p["file"])
            pending.clear()
            entries = combined
        p = make(entries,split or size(entries)==limit)
        packs.append(p)
        if not p["sealed"]:
            pending.append(p)
    if new:
        atomic(root/"index.json",data)
    return packs


def catalog(folder):
    result = {}
    for path in folder.glob("*.pack.zip"):
        try:
            with zipfile.ZipFile(path) as z:
                for m in z.infolist():
                    match = NAME.fullmatch(m.filename)
                    if match and not m.compress_type and m.file_size<=LIMIT:
                        result.setdefault(match[1],{})[int(match[2] or 0)] = (
                            path,m.filename,int(match[3] or 1))
        except zipfile.BadZipFile:
            continue
    return result


def extract(index,name,target):
    parts = index[name]
    count = parts[0][2]
    if not count or count!=len(parts):
        raise ValueError("incomplete ciphertext")
    with target.open("xb") as out:
        for i in range(count):
            path,member,total = parts[i]
            if total!=count:
                raise ValueError("inconsistent parts")
            with zipfile.ZipFile(path) as z:
                out.write(z.read(member))
