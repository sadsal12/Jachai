import os
import sys
from pathlib import Path

import pytest

# Deterministic, fast tests: no model download, real (non-mock) pipeline.
os.environ.setdefault("ENABLE_ML", "false")
os.environ.setdefault("MOCK_MODE", "false")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app import config, db  # noqa: E402


@pytest.fixture(autouse=True)
def fresh_db(tmp_path, monkeypatch):
    """Every test gets its own empty database and dev-echoed sign-in codes (no SMS/SMTP)."""
    monkeypatch.setattr(config, "DB_PATH", str(tmp_path / "jachai.db"))
    monkeypatch.setattr(config, "OTP_DEV_ECHO", True)
    monkeypatch.setattr(config, "OTP_RESEND_S", 60)
    from app import auth
    auth._ip_hits.clear()
    yield
    db.close()


class Clock:
    """Moves db.now() forward without sleeping."""

    def __init__(self, monkeypatch, start: float = 1_800_000_000.0):
        self.t = start
        monkeypatch.setattr(db, "now", lambda: self.t)

    def advance(self, seconds: float):
        self.t += seconds


@pytest.fixture()
def clock(monkeypatch):
    return Clock(monkeypatch)


def signup(client, name="Rahima Begum", phone="01712345678", email="rahima@example.com", device="dev-1",
           plan=None) -> str:
    """Creates an account through the real endpoints and returns its bearer token."""
    r = client.post("/auth/signup/start", json={"name": name, "phone": phone, "email": email})
    assert r.status_code == 200, r.text
    sent = r.json()["sent"]
    r = client.post("/auth/signup/verify", headers={"X-Jachai-Device": device}, json={
        "name": name, "phone": phone, "email": email,
        "email_code": sent["email"]["dev_code"], "sms_code": sent.get("sms", {}).get("dev_code"),
    })
    assert r.status_code == 200, r.text
    token = r.json()["token"]
    if plan:
        r = client.post("/me/plan", json={"plan": plan}, headers=auth_headers(token, device))
        assert r.status_code == 200, r.text
    return token


def auth_headers(token: str, device: str = "dev-1") -> dict:
    return {"Authorization": f"Bearer {token}", "X-Jachai-Device": device}
