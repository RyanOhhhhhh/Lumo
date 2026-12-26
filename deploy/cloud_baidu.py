"""Baidu Netdisk transport. Credentials stay outside the web app and backups."""
import hashlib
import json
import os
import re
import sys
import time
from pathlib import Path

from cloud_backup import CONFIG, atomic

API = "https://pan.baidu.com/rest/2.0/xpan/file"
PART = "https://d.pcs.baidu.com/rest/2.0/pcs/superfile2"
TOKEN = "https://openapi.baidu.com/oauth/2.0/token"
BLOCK = 4 * 1024 * 1024


def call(url, params, data=None, files=None):
    import requests
    response = requests.request("POST" if data is not None or files else "GET",
                                url, params=params, data=data, files=files,
                                timeout=(12,120), allow_redirects=False)
    if response.status_code != 200:
        raise RuntimeError("HTTP " + str(response.status_code))
    result = response.json()
    if result.get("error") or result.get("error_code") or result.get("errno",0) != 0:
        code = result.get("errno",result.get("error_code",-1))
        raise RuntimeError("Baidu error " + str(code if isinstance(code,int) else -1))
    return result


def credentials(path, new=None):
    conf = new if new else json.loads(path.read_text(encoding="utf8"))
    if not re.fullmatch(r"[\w.\- ]{1,80}", conf["app"]) or conf["app"].strip(". ") == "":
        raise ValueError("invalid app name")
    if new or time.time()+3600 >= conf["expires"]:
        grant = dict(grant_type="authorization_code",code=conf.pop("code"),redirect_uri="oob") if new else dict(
            grant_type="refresh_token",refresh_token=conf["refresh_token"])
        reply = call(TOKEN,dict(client_id=conf["key"],client_secret=conf["secret"],**grant))
        conf.update(token=reply["access_token"],expires=time.time()+int(reply["expires_in"] or 0),
                    refresh_token=reply.get("refresh_token") or conf.get("refresh_token"))
        if not conf["refresh_token"] or not conf["token"]:
            raise ValueError("missing authorization")
        atomic(path,conf)
    return conf


def upload(path, file, meta):
    packed = file.name.endswith(".pack.zip")
    if file.is_symlink() or not re.fullmatch(r"[0-9a-f]{32}(?:(?:\.snapshot)?\.age|\.pack\.zip)", file.name):
        raise ValueError("not an encrypted backup")
    size = file.stat().st_size
    if size != meta["bytes"] or size > BLOCK*1024:
        raise ValueError("check file size or split backup")
    blocks = []
    digest = hashlib.sha256()
    with file.open("rb") as stream:
        if packed:
            from cloud_pack import validate
            validate(file)
        elif stream.read(22) != b"age-encryption.org/v1\n":
            raise ValueError("bad envelope")
        stream.seek(0)
        while chunk := stream.read(BLOCK):
            digest.update(chunk)
            blocks.append(hashlib.md5(chunk,usedforsecurity=False).hexdigest())
        if digest.hexdigest() != meta["sha256"]:
            raise ValueError("digest mismatch")
        conf = credentials(path)
        remote = "/apps/" + conf["app"] + "/" + file.name
        token = conf["token"]
        fields = dict(path=remote,size=size,isdir=0,block_list=json.dumps(blocks,separators=(",",":")),rtype=3)
        before = call(API,dict(method="precreate",access_token=token),dict(fields,autoinit=1))
        if before.get("return_type") == 2:
            result = before.get("info") or before
        else:
            upload_id = before["uploadid"]
            for n in before.get("block_list",range(len(blocks))):
                n = int(n)
                if not 0 <= n < len(blocks):
                    raise ValueError("bad block number")
                stream.seek(n*BLOCK)
                chunk = stream.read(BLOCK)
                response = call(PART,dict(method="upload",access_token=token,type="tmpfile",path=remote,
                                           uploadid=upload_id,partseq=n),files={"file":("part",chunk)})
                if response["md5"].lower() != blocks[n]:
                    raise ValueError("part checksum")
            result = call(API,dict(method="create",access_token=token),dict(fields,uploadid=upload_id))
    if result.get("path") != remote or int(result.get("size",-1)) != size or not result.get("fs_id"):
        raise ValueError("upload not confirmed")


if __name__ == "__main__":
    os.umask(0o077)
    try:
        if sys.argv[1:] != ["authorize"]:
            raise ValueError()
        credentials(CONFIG/"baidu.json",json.loads(sys.stdin.buffer.read().decode("utf8")))
        print("Baidu authorization saved on N100.")
    except Exception as e:
        print("Authorization failed:", type(e).__name__,file=sys.stderr)
        sys.exit(1)
