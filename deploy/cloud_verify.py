"""Weekly read-back of the retained encrypted backup set. Never persist download URLs."""
import hashlib
import json
import os
import sys
from cloud_backup import atomic
from cloud_space import prune, track
import time
from urllib.parse import urlsplit, urlunsplit, urljoin

from cloud_backup import CONFIG, ROOT
from cloud_baidu import API, call, credentials
from cloud_health import OPS, publish

METADATA = "https://pan.baidu.com/rest/2.0/xpan/multimedia"


class IntegrityError(Exception):
    pass


def checked_url(url):
    parsed = urlsplit(url)
    if (parsed.scheme not in ("http","https") or parsed.username is not None
            or parsed.port not in (None,443) or not (parsed.hostname or "").endswith(
                (".baidu.com",".baidupcs.com",".baidubce.com"))):
        raise ValueError("download host")
    return urlunsplit(parsed._replace(scheme="https"))


def read_back(item, fsid, token):
    import requests
    meta = call(METADATA,dict(method="filemetas",access_token=token,
                              fsids=json.dumps([fsid]),dlink=1))
    row, = meta["list"]
    url = checked_url(row["dlink"])
    for hop in range(6):
        with requests.get(url,params={"access_token":token} if hop==0 else None,
                          headers={"User-Agent":"pan.baidu.com"},timeout=(10,60),
                          stream=True,allow_redirects=False) as response:
            if response.is_redirect:
                url = checked_url(urljoin(url,response.headers["Location"]))
                continue
            if response.status_code!=200:
                raise RuntimeError("download unavailable")
            verify_chunks(item,response.iter_content(256*1024))
            return
    raise RuntimeError("too many redirects")


def verify_chunks(item,chunks):
    h = hashlib.sha256()
    length = 0
    for chunk in chunks:
        length += len(chunk)
        if length>item["bytes"]:
            raise IntegrityError()
        h.update(chunk)
    if length!=item["bytes"] or h.hexdigest()!=item["sha256"]:
        raise IntegrityError()


def listing(auth):
    remote = {}
    start = 0
    while True:
        page = call(API,dict(method="list",access_token=auth["token"],dir="/apps/"+auth["app"],
                             start=start,limit=1000,order="name"))["list"]
        if not page:
            break
        for row in page:
            name = row["server_filename"]
            if name in remote:
                raise RuntimeError("listing changed")
            remote[name] = row
        start += len(page)
    return remote


def run(stats,cleanup=False):
    path = ROOT/"whole/index.json"
    index = json.loads(path.read_bytes())
    items = [*index["history"],*index["packs"].values()]
    if not index["history"] or not items or not all(i.get("sent") for i in items):
        raise RuntimeError("incomplete upload")
    auth = credentials(CONFIG/"baidu.json")
    remote = listing(auth)
    for item in items:
        row = remote.get(item["file"])
        if not row or int(row["size"])!=item["bytes"]:
            raise IntegrityError()
        for attempt in range(2):
            try:
                read_back(item,row["fs_id"],auth["token"])
                break
            except IntegrityError:
                raise
            except Exception:
                if attempt:
                    raise
                time.sleep(4)
        stats["files"] += 1
        stats["size"] += item["bytes"]
    if cleanup:
        stats["removed"] = prune(index,remote,auth,int(time.time()),read_back,listing)
        if stats["removed"]:
            remote = listing(auth)
    track(index,[],{k:int(v["size"]) for k,v in remote.items()},int(time.time()))
    atomic(path,index)
    publish("space.json",index["space"])


def main():
    import fcntl
    os.umask(0o077)
    with (ROOT/"lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        try:
            previous = json.loads((OPS/"verify.json").read_bytes()).get("success")
        except (OSError,ValueError,AttributeError):
            previous = None
        stats = dict(attempt=int(time.time()),success=previous,failed=True,mismatch=False,files=0,size=0)
        try:
            run(stats,sys.argv[1:]==["--prune"])
        except Exception as exc:
            stats["mismatch"] = isinstance(exc,IntegrityError)
            print("read-back failed",type(exc).__name__)
        else:
            stats.update(success=int(time.time()),failed=False)
        publish("verify.json",stats)
        print(json.dumps(stats))
        return int(stats["failed"])


if __name__=="__main__":
    raise SystemExit(main())
