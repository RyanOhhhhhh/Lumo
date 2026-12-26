"""Host-only checks. Export aggregate counters, never paths or credentials."""
import json
import os
import sqlite3
import tempfile
import time
from contextlib import closing
from pathlib import Path
from cloud_backup import STATE, ROOT, inventory, atomic

OPS = STATE.parent/"ops"


def publish(name, values, directory=OPS):
    directory.mkdir(exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=directory,mode="w",delete=False) as f:
        json.dump(values,f)
    os.chmod(f.name,0o644)
    os.replace(f.name,directory/name)


def record(success, data=None, directory=OPS, stage=None):
    try:
        last = json.loads((directory/"cloud.json").read_bytes())
    except (OSError,ValueError):
        last = {}
    if not isinstance(last, dict):
        last = {}
    now = int(time.time())
    report = dict(attempt=now,failed=not success,success=last.get("success"),
                  versions=last.get("versions",0),size=last.get("size",0))
    if success:
        items = [*data["packs"].values(),*data["history"]]
        report.update(success=now,versions=len(data["history"]),size=sum(i["bytes"] for i in items))
    if not success and stage in ("recipient","authorization","archive","sync","report"):
        report["stage"] = stage
    if success and "space" in data:
        publish("space.json",data["space"],directory)
    publish("cloud.json",report,directory)


def audit(state=STATE):
    media = state/"media"
    if not media.is_dir():
        raise OSError("media not mounted")
    with closing(sqlite3.connect((state/"liuguang.db").as_uri()+"?mode=ro",uri=True)) as db:
        db.execute("BEGIN")
        refs,_ = inventory(db)
    actual = {p.relative_to(media).as_posix():p.stat().st_size
              for p in media.rglob("*") if p.is_file() and not p.is_symlink()}
    return dict(checked=int(time.time()),failed=False,files=len(actual),
                missing=len(refs.keys()-actual.keys()),orphan=len(actual.keys()-refs.keys()),
                invalid=sum(not actual[k] or (refs[k] is not None and actual[k]!=refs[k])
                            for k in refs.keys() & actual.keys()))


if __name__=="__main__":
    try:
        report = audit()
    except Exception:
        publish("audit.json",dict(checked=int(time.time()),failed=True))
        raise SystemExit(1)
    publish("audit.json",report)
    print(report)
