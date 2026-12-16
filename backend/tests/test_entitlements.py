import pytest
from fastapi.testclient import TestClient

from app import config, db
from app.main import app
from conftest import auth_headers, signup

TEXT = {"text": "Bangladesh won the cricket match against Sri Lanka by five wickets today"}


@pytest.fixture()
def client():
    with TestClient(app) as c:
        yield c


def check(client, h, key=None):
    headers = dict(h, **({"Idempotency-Key": key} if key else {}))
    return client.post("/verify/text", json=TEXT, headers=headers)


def test_free_quota_rolling_window(client, clock):
    h = auth_headers(signup(client, plan="free"))
    for i in range(config.FREE_CHECKS):
        assert check(client, h).status_code == 202
        clock.advance(3600)  # one check an hour
    me = client.get("/me", headers=h).json()["entitlement"]
    assert me["checks_left"] == 0
    r = check(client, h)
    assert r.status_code == 402
    detail = r.json()["detail"]
    assert detail["code"] == "quota" and detail["tier"] == "free"
    # The first check (made 5 h ago) leaves the 24 h window 19 h from now.
    assert detail["next_free_at"] == pytest.approx(clock.t - 5 * 3600 + config.FREE_WINDOW_H * 3600)
    clock.advance(19 * 3600 + 1)
    assert client.get("/me", headers=h).json()["entitlement"]["checks_left"] == 1
    assert check(client, h).status_code == 202
    assert check(client, h).status_code == 402


def test_rejected_input_is_not_charged(client):
    h = auth_headers(signup(client))
    assert client.post("/verify/media", headers=h,
                       files={"file": ("doc.pdf", b"%PDF", "application/pdf")}).status_code == 415
    assert client.post("/verify/media", headers=h, files={"file": ("x.jpg", b"", "image/jpeg")}).status_code == 400
    assert client.post("/verify/text", headers=h, json={"text": "   "}).status_code == 400
    assert client.get("/me", headers=h).json()["entitlement"]["checks_left"] == config.FREE_CHECKS


def test_idempotency_key_double_tap(client, clock):
    h = auth_headers(signup(client))
    first = check(client, h, key="tap-1").json()["job_id"]
    second = check(client, h, key="tap-1").json()["job_id"]
    assert first == second
    assert client.get("/me", headers=h).json()["entitlement"]["checks_left"] == config.FREE_CHECKS - 1
    clock.advance(config.IDEMPOTENCY_TTL_S + 1)
    assert check(client, h, key="tap-1").json()["job_id"] != first  # an old key is a new request


def test_idempotency_replay_allowed_after_quota_used(client):
    h = auth_headers(signup(client))
    for i in range(config.FREE_CHECKS):
        last = check(client, h, key=f"k{i}").json()["job_id"]
    # Retrying the 5th request (e.g. the response was lost) returns its job instead of a 402.
    r = check(client, h, key=f"k{config.FREE_CHECKS - 1}")
    assert r.status_code == 202 and r.json()["job_id"] == last


def test_idempotency_is_per_user(client):
    a = auth_headers(signup(client))
    b = auth_headers(signup(client, phone="01812345678", email="b@example.com", device="dev-2"))
    assert check(client, a, key="same").json()["job_id"] != check(client, b, key="same").json()["job_id"]


def test_media_quota(client):
    h = auth_headers(signup(client))
    for _ in range(config.FREE_CHECKS):
        assert client.post("/verify/media", headers=h,
                           files={"file": ("x.jpg", b"not a jpeg", "image/jpeg")}).status_code == 202
    r = client.post("/verify/media", headers=h, files={"file": ("x.jpg", b"not a jpeg", "image/jpeg")})
    assert r.status_code == 402


def test_trial_unlimited_then_expires(client, clock):
    h = auth_headers(signup(client, plan="trial"))
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["tier"] == "trial" and st["unlimited"] and st["trial_available"] is False
    assert st["expires_at"] == pytest.approx(clock.t + config.TRIAL_DAYS * 86400)
    for _ in range(config.FREE_CHECKS + 3):
        assert check(client, h).status_code == 202
    clock.advance(config.TRIAL_DAYS * 86400 + 1)
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["tier"] == "expired" and not st["unlimited"]
    # Checks made during the trial (inside the window) don't count once it ends, because the window moved on.
    assert st["checks_left"] == config.FREE_CHECKS


def test_trial_once_per_account(client):
    h = auth_headers(signup(client, plan="trial"))
    r = client.post("/me/plan", json={"plan": "trial"}, headers=h)
    assert r.status_code == 409


def test_trial_once_per_device(client):
    signup(client, plan="trial", device="shared-phone")
    h2 = auth_headers(signup(client, phone="01812345678", email="b@example.com", device="shared-phone"),
                      "shared-phone")
    assert client.get("/me", headers=h2).json()["entitlement"]["trial_available"] is False
    r = client.post("/me/plan", json={"plan": "trial"}, headers=h2)
    assert r.status_code == 409 and r.json()["detail"]["code"] == "trial_used"


def test_choose_free_plan(client):
    h = auth_headers(signup(client))
    r = client.post("/me/plan", json={"plan": "free"}, headers=h)
    assert r.status_code == 200 and r.json()["entitlement"]["tier"] == "free"
    assert client.get("/me", headers=h).json()["user"]["plan_chosen"] == "free"
    assert client.post("/me/plan", json={"plan": "monthly"}, headers=h).status_code == 400


def test_database_survives_restart(client, tmp_path):
    token = signup(client, plan="trial")
    db.close()  # simulates a server restart: everything comes back from the file
    assert client.get("/me", headers=auth_headers(token)).json()["entitlement"]["tier"] == "trial"
