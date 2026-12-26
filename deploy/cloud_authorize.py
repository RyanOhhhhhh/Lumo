"""Interactive Windows bootstrap. No secrets in process arguments."""
import getpass
import json
import os
from pathlib import Path
import subprocess
import sys
from urllib.parse import urlencode
import webbrowser


def main():
    if not sys.stdin.isatty():
        raise SystemExit("请在本机终端运行")
    host = os.getenv("LUMO_CLOUD_HOST", "lumo@192.168.31.26")
    identity = os.getenv("LUMO_CLOUD_IDENTITY", str(Path.home()/".ssh/id_ed25519_n100"))
    ssh = ["ssh.exe","-o","BatchMode=yes","-o","IdentitiesOnly=yes","-o",
           "StrictHostKeyChecking=yes","-i",identity,host]
    base = "cd ~/.local/share/lumo-cloud && "
    subprocess.run(ssh+[base+"test -f cloud_baidu.py"], check=True)
    app = input("百度网盘应用目录名（不含 /apps/） ").strip()
    key = input("AppKey ").strip()
    secret = getpass.getpass("SecretKey（输入隐藏） ").strip()
    if not all((key, secret, app)):
        raise SystemExit("信息不完整")
    url = "https://openapi.baidu.com/oauth/2.0/authorize?" + urlencode(dict(
        client_id=key, redirect_uri="oob", response_type="code", scope="basic,netdisk", display="page"))
    if not webbrowser.open(url):
        raise SystemExit("无法打开浏览器")
    code = getpass.getpass("确认浏览器中的百度账号和应用后，粘贴授权码（输入隐藏） ").strip()
    if not code:
        raise SystemExit("缺少授权码")
    payload = json.dumps(dict(app=app,key=key,secret=secret,code=code)).encode()
    subprocess.run(ssh+[base+"python3 -Bu cloud_baidu.py authorize && python3 -Bu cloud_backup.py upload"],
                   input=payload,check=True)
    print("已完成。请在网盘应用目录核对 .age 文件。")


if __name__ == "__main__":
    main()
