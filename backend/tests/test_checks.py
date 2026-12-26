from app.config import get_settings
from app.schemas import HostStatus
from app.services import checks


def test_registration_policy_and_permissions(client, admin_headers, second_user, monkeypatch):
    path = "/api/admin/registration"
    public = "/api/auth/registration"
    settings = get_settings()
    monkeypatch.setattr(settings, "allow_registration", True)
    other = {"Authorization": "Bearer " + second_user["token"]}
    assert client.get("/api/admin/checks").status_code == 401
    assert client.get("/api/admin/checks", headers=other).status_code == 403
    assert client.patch(path, headers=other, json={"enabled": False}).status_code == 403
    assert client.get(public).json() == {"enabled": True}
    try:
        assert client.patch(path, headers=admin_headers, json={"enabled": False}).status_code == 200
        assert client.get(public).json() == {"enabled": False}
        assert client.post("/api/auth/register", json={
            "username": "closedtest", "password": "fixture-example",
        }).status_code == 403
        assert client.get("/api/auth/me", headers=other).status_code == 200
        assert client.get("/api/admin/checks", headers=admin_headers).json()["registration_open"] is False
        monkeypatch.setattr(settings, "allow_registration", False)
        assert client.patch(path, headers=admin_headers, json={"enabled": True}).status_code == 403
    finally:
        monkeypatch.setattr(settings, "allow_registration", True)
        assert client.patch(path, headers=admin_headers, json={"enabled": True}).status_code == 200
    assert client.get(public).json()["enabled"]


def test_health_boundaries():
    now = 1700000000
    host = HostStatus(checked_at=now, last_sync=now-3600, cert_end=now+31*86400,
                      recycle_installed=True, timer_active=True)
    from app.schemas import CloudCheck, MediaCheck, VerifyCheck
    host.verify = VerifyCheck(attempt=now,success=now-8*86400,failed=False)
    host.cloud = CloudCheck(attempt=now,success=now,failed=False)
    host.audit = MediaCheck(checked=now,failed=False)
    from app.schemas import SpaceCheck
    host.space = SpaceCheck(checked=now-36*3600,total=20,files=2,pending=10,eligible=0,blocked=False)
    assert checks.warnings(host, now, 100*1024**3, 200*1024**3) == []
    for timestamp in (now-36*3600-1, now+1):
        host.space.checked = timestamp
        assert "网盘空间统计" in "".join(checks.warnings(host,now,100*1024**3,200*1024**3))
    host.space.checked = now
    host.space.blocked = True
    assert "暂停清理" in "".join(checks.warnings(host,now,100*1024**3,200*1024**3))
    host.space.blocked = False
    host.audit.checked = now-36*3600
    assert not checks.warnings(host,now,100*1024**3,200*1024**3)
    host.audit.checked -= 1
    host.verify.success -= 1
    alerts = " ".join(checks.warnings(host,now,100*1024**3,200*1024**3))
    assert "36 小时" in alerts and "8 天" in alerts
    host.verify.failed = True
    host.verify.mismatch = True
    host.audit.checked = now
    assert "校验不一致" in " ".join(checks.warnings(host,now,100*1024**3,200*1024**3))
    host.cloud.failed = True
    host.cloud.stage = "authorization"
    assert "令牌刷新" in "".join(checks.warnings(host, now, 100*1024**3, 200*1024**3))
    host.audit.orphan = 1
    alerts = " ".join(checks.warnings(host, now, 100*1024**3, 200*1024**3))
    assert "备份失败" in alerts and "未引用 1" in alerts
    host.last_sync = now - 37*3600
    host.cert_end = now + 30*86400
    host.checked_at -= 3601
    host.unhealthy_ports = [443]
    host.recycle_installed = False
    message = " ".join(checks.warnings(host, now, 1024, 2048))
    for term in ("36 小时", "证书", "一小时", "443", "回收", "空间"):
        assert term in message


def test_host_status_never_returns_raw_logs(client, admin_headers, monkeypatch, tmp_path):
    path = tmp_path / "status.json"
    monkeypatch.setattr(checks, "REPORT", path)
    for content in ("broken", '{"checked_at":1,"ignored":"internal-value"}'):
        path.write_text(content, encoding="utf-8")
        response = client.get("/api/admin/checks", headers=admin_headers)
        assert response.status_code == 200
        assert "internal-value" not in response.text
        assert response.json()["warnings"]


def test_backup_status_filters_private_fields(client, admin_headers, monkeypatch, tmp_path):
    import time
    import json

    now = int(time.time())
    path = tmp_path/"status.json"
    monkeypatch.setattr(checks, "REPORT", path)
    path.write_text(json.dumps({"checked_at":now}))
    (tmp_path/"cloud.json").write_text(json.dumps(dict(attempt=now, success=now, failed=False,
                                                     versions=3, token="ignored-value")))
    (tmp_path/"audit.json").write_text(json.dumps(dict(checked=now, failed=False, missing=1)))
    r = client.get("/api/admin/checks", headers=admin_headers)
    assert r.json()["host"]["cloud"]["versions"] == 3
    assert "网盘空间统计" in "".join(r.json()["warnings"])
    assert "ignored-value" not in r.text
    assert "缺失 1" in " ".join(r.json()["warnings"])
    (tmp_path/"cloud.json").write_text("broken")
    r = client.get("/api/admin/checks", headers=admin_headers)
    assert r.json()["host"]["cloud"] is None
    assert r.json()["host"]["audit"]["missing"] == 1



def test_invalid_space_reports(client, admin_headers, monkeypatch, tmp_path):
    import json
    path = tmp_path / "status.json"
    monkeypatch.setattr(checks, "REPORT", path)
    path.write_text('{"checked_at":1}')
    for override in (dict(files=-1), dict(total=1), dict(eligible=6), dict(blocked=True)):
        values = dict(checked=1, total=10, pending=5, eligible=2, files=2, blocked=False)
        (tmp_path / "space.json").write_text(json.dumps({**values, **override}))
        report = client.get("/api/admin/checks", headers=admin_headers).json()
        assert report["host"]["space"] is None
        assert "网盘空间统计" in "".join(report["warnings"])
