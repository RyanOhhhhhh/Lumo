"""Restore v3 without extracting arbitrary archive paths."""
from contextlib import closing
import hashlib
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import tarfile
import tempfile
from cloud_backup import inventory
from cloud_delta import sha


def restore(age,key,item,dest):
    dest.mkdir(mode=0o700)
    files = item["files"]
    with tempfile.TemporaryDirectory(dir=dest) as folder:
        tmp = Path(folder)
        wanted = {}
        for digest,parts in item["objects"].items():
            if not re.fullmatch("[0-9a-f]{64}",digest):
                raise ValueError("invalid digest")
            for i,(bundle,label,n,checksum) in enumerate(parts):
                if not re.fullmatch(r"[0-9a-f]{32}\.age",bundle):
                    raise ValueError("invalid bundle")
                wanted.setdefault(bundle,{})[label] = (tmp/(digest+"."+str(i)),n,checksum)
        for name,entries in wanted.items():
            path = tmp/"clear.tar"
            with path.open("wb") as f:
                subprocess.run([age,"-d","-i",key,Path(item["_source"])/name],stdout=f,
                               stderr=subprocess.PIPE,check=True)
            with tarfile.open(path,"r:") as archive:
                for member in archive:
                    if member.name not in entries:
                        continue
                    target,n,checksum = entries.pop(member.name)
                    if not member.isfile() or member.size!=n:
                        raise ValueError("invalid member")
                    with target.open("xb") as f:
                        shutil.copyfileobj(archive.extractfile(member),f)
                    if sha(target)!=checksum:
                        raise ValueError("part mismatch")
            path.unlink()
            if entries:
                raise ValueError("missing member")

        def unpack(name):
            digest = files[name]
            parts = item["objects"][digest]
            target = dest/name
            if not target.resolve().is_relative_to(dest.resolve()):
                raise ValueError("invalid name")
            target.parent.mkdir(parents=True,exist_ok=True)
            with target.open("xb") as f:
                for i in range(len(parts)):
                    with (tmp/(digest+"."+str(i))).open("rb") as src:
                        shutil.copyfileobj(src,f)
            if sha(target)!=digest:
                raise ValueError("file mismatch")
            return target

        db = unpack("db/liuguang.db")
        with closing(sqlite3.connect(db)) as conn:
            refs,counts = inventory(conn)
        if counts!=item["counts"] or len(refs)+1!=len(files):
            raise ValueError("inventory mismatch")
        for k,size in refs.items():
            actual = unpack("media/"+k).stat().st_size
            if not actual or size is not None and size!=actual:
                raise ValueError("media mismatch")
        return counts
