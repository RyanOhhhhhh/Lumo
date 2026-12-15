"""留光主机巡检。普通用户运行，报告不包含日志原文、私钥或账号。"""

import argparse
import datetime as dt
import hashlib
from http.client import HTTPResponse
import json
import os
from pathlib import Path
import re
import socket
import ssl
import subprocess
import tempfile
import time
SHANGHAI = dt.timezone(dt.timedelta(hours=8))


def latest_sync(lines):
    """只认正式同步的完成标记。预演、挂载检查和中断不刷新成功时间。"""
    latest = None
    mode = None
    warned = False
    for line in lines:
        if "=== 开始（模式 " in line:
            mode = "running" if "（模式 sync）" in line else None
            if mode:
                warned = False
        elif mode == "running":
            if "超出安全阈值" in line or "比例太高" in line:
                warned = True
            if "失败：" in line:
                mode = "failed"
            elif re.search(r"=== 完成(?:（sync）)?\s*===", line):
                try:
                    stamp = dt.datetime.strptime(line[:19], "%Y-%m-%d %H:%M:%S")
                except ValueError:
                    continue
                latest = int(stamp.replace(tzinfo=SHANGHAI).timestamp())
                mode = "done"
    return latest, mode, warned


def probe(host, port):
    ctx = ssl.create_default_context()
    with socket.create_connection(("127.0.0.1", port), timeout=5) as raw:
        with ctx.wrap_socket(raw, server_hostname=host) as conn:
            end = int(ssl.cert_time_to_seconds(conn.getpeercert()["notAfter"]))
            conn.sendall(f"GET /api/health HTTP/1.1\r\nHost: {host}:{port}\r\nConnection: close\r\n\r\n".encode("ascii"))
            with HTTPResponse(conn) as response:
                response.begin()
                return end, response.status == 200 and json.loads(response.read(4096)).get("status") == "ok"


def active(unit):
    return subprocess.run(
        ["systemctl", "is-active", "--quiet", unit], timeout=5, check=False
    ).returncode == 0


def collect(data, host, nas_script):
    now = int(time.time())
    report = {"checked_at": now, "last_sync": None, "cert_end": None, "recycle_installed": None,
              "timer_active": None, "sync_failed": False, "prune_warning": False}
    try:
        with (data / "nas-sync.log").open("rb") as log:
            log.seek(max(0, os.fstat(log.fileno()).st_size - 256 * 1024))
            lines = log.read().decode("utf-8", errors="replace").splitlines()
        last, mode, warning = latest_sync(lines)
        report.update(last_sync=last, sync_failed=mode == "failed", prune_warning=warning)
    except OSError:
        pass
    try:
        report["timer_active"] = active("lumo-nas-sync.timer")
        report["sync_failed"] |= subprocess.run(
            ["systemctl", "is-failed", "--quiet", "lumo-nas-sync.service"], timeout=5
        ).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        pass
    try:
        installed = Path("/usr/local/bin/lumo-nas-sync").read_bytes()
        report["recycle_installed"] = hashlib.sha256(installed).hexdigest() == nas_script
    except OSError:
        pass
    try:
        previous = json.loads((data / "ops/status.json").read_text())
        report["last_outage"] = previous.get("last_outage")
    except (OSError, ValueError, AttributeError):
        report["last_outage"] = None
    report["unhealthy_ports"] = []
    for port in (443, 8443):
        try:
            end, ok = probe(host, port)
            report["cert_end"] = min(report["cert_end"] or end, end)
        except Exception:
            ok = False
        if not ok:
            report["unhealthy_ports"].append(port)
            report["last_outage"] = now
    return report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", type=Path, required=True)
    parser.add_argument("--domain", required=True)
    parser.add_argument("--nas-sha", required=True)
    args = parser.parse_args()
    directory = args.data / "ops"
    directory.mkdir(exist_ok=True)
    report = collect(args.data, args.domain, args.nas_sha)
    with tempfile.NamedTemporaryFile(dir=directory, mode="w", delete=False) as f:
        json.dump(report, f)
    os.chmod(f.name, 0o644)
    os.replace(f.name, directory / "status.json")


if __name__ == "__main__":
    main()
