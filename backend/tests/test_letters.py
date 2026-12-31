import base64


def test_vault(client, admin_headers, second_user):
    path = "/api/letters"
    other = {"Authorization": "Bearer " + second_user["token"]}
    assert client.get(path).status_code == 401
    packet = {"revision": "", "archive": base64.b64encode(b"LUMOLTR1" + bytes(64)).decode()}
    def send(**fields):
        return client.post(path, headers=admin_headers, json={**packet, **fields})

    assert send(archive="not-base64").status_code == 422
    assert send(archive="AAAA").status_code == 422
    assert send(user_id=2).status_code == 422
    rev = send().json()["revision"]
    assert send().status_code == 409
    assert client.get(path, headers=other).json() == {"revision": ""}
    assert client.post(path, headers=other, json={**packet, "revision": rev}).status_code == 409
    assert client.get(path, headers=admin_headers, params={"known": rev}).json() == {"revision": rev}
    latest = send(revision=rev).json()["revision"]
    assert latest != rev
    assert send(revision=rev).status_code == 409
    result = client.get(path, headers=admin_headers)
    assert result.json() == {**packet, "revision": latest}
    assert "no-store" in result.headers["cache-control"]
