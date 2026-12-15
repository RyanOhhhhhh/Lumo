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
    assert checks.warnings(host, now, 100*1024**3, 200*1024**3) == []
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
