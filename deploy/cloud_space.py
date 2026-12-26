"""Account for the backup directory only. Unknown files block automatic cleanup."""
import json
import re
from cloud_baidu import API, call

GRACE = 30 * 86400
NAME = re.compile(r"[a-f0-9]{32}(?:\.snapshot)?\.age")


def live_files(data):
    return set(data["packs"]) | {s["file"] for s in data["history"]}


def track(data, previous, sizes, now):
    live = live_files(data)
    pending = data.setdefault("cloud_retired", {})
    # Import old local receipts before the seven-day local cache eviction.
    for name,info in data.get("retired",{}).items():
        if name in sizes and name not in live and NAME.fullmatch(name):
            pending.setdefault(name,dict(at=now,sha256=info["digest"],bytes=sizes[name]))
    for obj in previous:
        name = obj["file"]
        if name not in live and obj.get("sent") and NAME.fullmatch(name):
            pending.setdefault(name,dict(at=now,sha256=obj["sha256"],bytes=obj["bytes"],
                                         refs=obj.get("refs",[])))
    for name in list(pending):
        if name in live or name not in sizes:
            del pending[name]
    data["space"],_ = plan(data,sizes,now)


def plan(data,sizes,now):
    live = live_files(data)
    pending = data.get("cloud_retired",{})
    present = set(pending).intersection(sizes)-live
    blocked = bool(set(sizes)-live-present or live-set(sizes) or not data["history"])
    for item in [*data["history"], *data["packs"].values()]:
        if not item.get("sent") or sizes.get(item["file"]) != item["bytes"]:
            blocked = True
    for s in data["history"]:
        if not s.get("refs") or set(s["refs"])-set(data["packs"]):
            blocked = True
    for name in present:
        info = pending[name]
        if (not NAME.fullmatch(name) or info["bytes"]!=sizes[name] or info["at"]>now
                or not re.fullmatch("[a-f0-9]{64}",info["sha256"])):
            blocked = True
    eligible = {k for k in present if now-pending[k]["at"]>=GRACE}
    for name in present-eligible:
        if name.endswith(".snapshot.age"):
            if not pending[name].get("refs"):
                eligible = {k for k in eligible if k.endswith(".snapshot.age")}
            else:
                eligible.difference_update(pending[name]["refs"])
    if blocked:
        eligible.clear()
    ordered = sorted(eligible,key=lambda k:(not k.endswith(".snapshot.age"),k))
    return dict(checked=now,total=sum(sizes.values()),files=len(sizes),blocked=blocked,
                pending=sum(sizes[k] for k in present),eligible=sum(sizes[k] for k in eligible)),ordered


def prune(data,remote,auth,now,read_back,relist):
    sizes = {k:int(v["size"]) for k,v in remote.items()}
    space,targets = plan(data,sizes,now)
    if space["blocked"]:
        raise RuntimeError("unrecognized inventory")
    if not targets:
        return 0
    directory = "/apps/"+auth["app"]+"/"
    for name in targets:
        row = remote[name]
        if row.get("isdir") or row["path"]!=directory+name:
            raise RuntimeError("unexpected path")
        read_back(data["cloud_retired"][name],row["fs_id"],auth["token"])
    # Confirm all object identities again before touching any remote file.
    def check(expected):
        rows = relist(auth)
        if set(rows)!=expected or any(
            any(rows[k].get(f)!=remote[k].get(f) for f in ("fs_id","size","path","md5"))
            for k in expected):
            raise RuntimeError("listing changed")
    expected = set(remote)
    check(expected)
    for snapshots in (True,False):
        names = [k for k in targets if k.endswith(".snapshot.age")==snapshots]
        for start in range(0,len(names),50):
            batch = names[start:start+50]
            result = call(API,dict(method="filemanager",opera="delete",access_token=auth["token"]),
                          {"async":0,"filelist":json.dumps([directory+n for n in batch],ensure_ascii=False)})
            if len(result.get("info",[]))!=len(batch) or any(r.get("errno")!=0 for r in result["info"]):
                raise RuntimeError("incomplete deletion")
            expected.difference_update(batch)
            check(expected)
    return len(targets)
