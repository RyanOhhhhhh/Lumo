import sys
import tempfile
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from cloud_pack import HEADER,plan,catalog,extract
from cloud_delta import sha

with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    data = dict(objects={})
    def add(n):
        path = root/(f"{len(data['objects']):032x}.age")
        path.write_bytes(HEADER+bytes(n-22))
        data["objects"][path.name] = dict(file=path.name,bytes=n,sha256=sha(path))
        return plan(root,data,64000)

    add(30000)
    packs = add(31682)
    assert len(packs)==2 and not packs[0]["sealed"]
    add(5000)
    assert [(p["bytes"],p["sealed"]) for p in packs]==[(62000,True),(5170,False)]
    add(58682)
    assert packs[-1]["sealed"] and packs[-1]["bytes"]==64000
    add(150000)
    assert all(p["bytes"]<=64000 for p in packs)
    index = catalog(root)
    for name,obj in data["objects"].items():
        dest = root/("test"+name)
        extract(index,name,dest)
        assert sha(dest)==obj["sha256"]
    print("PASS overflow, exact, oversized, extraction")
