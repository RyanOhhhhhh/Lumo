"""Runs as the API container user. Only derived JPEGs may be overwritten."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile

from PIL import Image
from app.services.images import render


def target(root, key):
    if not re.fullmatch(r"[1-9]\d*/[0-9a-f]{32}\.[A-Za-z0-9]{1,8}", key):
        raise ValueError("unexpected media key")
    path = root/key
    if path.resolve()!=path or path.is_symlink() or (path.exists() and not path.is_file()):
        raise ValueError("unsafe media path")
    return path


def fingerprint(path):
    try:
        s = path.stat()
        return s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns
    except FileNotFoundError:
        return None


def valid_image(path, jpeg=False):
    try:
        with Image.open(path) as image:
            if jpeg and image.format!="JPEG":
                return False
            image.load()
        return True
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        return False


def install(path, body, expected, still_current):
    path.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as output:
        temp = Path(output.name)
        try:
            output.write(body)
            output.flush()
            os.fsync(output.fileno())
            if hasattr(os,"fchmod"):
                os.fchmod(output.fileno(),0o644)
        except Exception:
            output.close()
            temp.unlink(missing_ok=True)
            raise
    try:
        if not still_current() or fingerprint(path)!=expected or path.resolve()!=path:
            raise ValueError("changed during repair")
        if expected is None:
            os.link(temp,path)  # no-clobber even if a file arrived concurrently
        else:
            os.replace(temp,path)
    finally:
        temp.unlink(missing_ok=True)


def fix(root,row,trusted,apply,current,thumb_size,display_max,source=None):
    mid,uid,orig,display,thumb,size = row
    if len({orig,display,thumb})!=3 or any(not k.startswith(f"{uid}/") for k in (orig,display,thumb)):
        raise ValueError("inconsistent owner")
    original,large,small = [target(root,k) for k in (orig,display,thumb)]
    recovered = rebuilt = 0
    if source is not None:
        if not trusted or len(source)!=size or hashlib.sha256(source).hexdigest()!=trusted:
            raise ValueError("unverified original")
        if not valid_image(io.BytesIO(source)):
            raise ValueError("undecodable backup")
        if apply:
            install(original,source,None,current)
            recovered = 1
    before = fingerprint(original)
    if before is None:
        return 0,0,0  # counted by host inventory
    if before[2]!=size:
        return recovered,0,0
    if trusted:
        with original.open("rb") as f:
            if hashlib.file_digest(f,"sha256").hexdigest()!=trusted:
                return recovered,0,1
    if not valid_image(original):
        return recovered,0,1
    broken = []
    for p,attr in ((large,"display"),(small,"thumb")):
        stamp = fingerprint(p)
        if not valid_image(p,True):
            broken.append((p,attr,stamp))
    if not broken:
        return recovered,0,0
    if not apply:
        return recovered,0,sum(1 for _,_,info in broken if info and info[2])
    rendered = render(original.read_bytes(),thumb_size,display_max)
    for p,attr,stamp in broken:
        body = getattr(rendered,attr)
        if not valid_image(io.BytesIO(body),True) or fingerprint(original)!=before:
            raise ValueError("unstable source")
        install(p,body,stamp,current)
        rebuilt += 1
    return recovered,rebuilt,0


def main():
    from app.config import get_settings
    from app.db import SessionLocal
    from sqlalchemy import text
    cfg = get_settings()
    root = cfg.media_root.resolve()
    request = json.loads(sys.stdin.buffer.readline())
    total = dict(recovered=0,rebuilt=0,bad=0,errors=0,scanned=0)
    sql = text("SELECT id,user_id,original_key,display_key,thumb_key,byte_size FROM media WHERE id=:id")
    def current():
        with SessionLocal() as db:
            saved = db.execute(sql,{"id":row[0]}).first()
            return saved is not None and list(saved)==row
    for row,digest in request["rows"]:
        try:
            restored,fixed,bad = fix(root,row,digest,request["apply"],current,
                                     cfg.thumb_size,cfg.display_max_size,
                                     sys.stdin.buffer.read() if request["source"] else None)
            total["recovered"] += restored
            total["rebuilt"] += fixed
            total["bad"] += bad
            total["scanned"] += 1
        except Exception:
            total["errors"] += 1
    print(json.dumps(total))


if __name__=="__main__":
    main()
