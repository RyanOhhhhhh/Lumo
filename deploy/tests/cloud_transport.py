"""Offline checks for Baidu multipart upload."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import cloud_baidu as b

parts = []
bad = False


def fake(url, params, data=None, files=None):
    if params["method"] == "precreate":
        return dict(uploadid="test", block_list=[0,1])
    if url == b.PART:
        chunk = files["file"][1]
        parts.append(chunk)
        return dict(md5="wrong" if bad else hashlib.md5(chunk).hexdigest())
    assert params["method"] == "create"
    return dict(path=data["path"], size=data["size"], fs_id=1)


b.call = fake
with tempfile.TemporaryDirectory() as tmp:
    cfg = Path(tmp)/"config"
    cfg.write_text(json.dumps(dict(app="test",expires=time.time()+7200,token="test")))
    file = Path(tmp)/("a"*32+".age")
    body = b"age-encryption.org/v1\n" + bytes(b.BLOCK)
    file.write_bytes(body)
    meta = dict(bytes=len(body),sha256=hashlib.sha256(body).hexdigest())
    b.upload(cfg,file,meta)
    assert b"".join(parts) == body
    bad = True
    for test in (meta,dict(meta,sha256="wrong")):
        try:
            b.upload(cfg,file,test)
        except ValueError:
            continue
        raise AssertionError("accepted invalid checksum")
    assert len(parts) == 3
print("PASS multipart and checksum rejection")
