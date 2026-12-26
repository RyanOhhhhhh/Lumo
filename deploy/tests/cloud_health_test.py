"""Offline check for host report isolation and retention safety."""
from pathlib import Path
import json
import sys
import tempfile
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from cloud_health import record
from cloud_whole import retire_cache, sha

with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    stale = root/("f"*32+".age")
    current = root/("e"*32+".age")
    for p in (stale,current):
        p.write_bytes(b"sample")
    items = [dict(file=p.name,sha256=sha(p),sent=True,bytes=6) for p in (current,stale)]
    data = dict(packs={current.name:items[0]},history=[])
    retire_cache(root,data,items,0)
    retire_cache(root,data,[],6*86400)
    assert stale.exists()
    stale.write_bytes(b"changed")
    retire_cache(root,data,[],7*86400)
    assert stale.exists()
    stale.write_bytes(b"sample")
    retire_cache(root,data,[],8*86400)
    assert not stale.exists() and current.exists()
    record(True,data,root)
    record(False,directory=root)
    r = json.loads((root/"cloud.json").read_bytes())
    assert r["success"] and r["failed"] and r["size"]==6
    print("PASS grace, changed ciphertext, live data, failure preserves success")
