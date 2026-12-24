import pytest
from fastapi.testclient import TestClient

from app import auth, config
from app.main import app
from conftest import auth_headers, signup

USER = {"name": "Rahima Begum", "phone": "01712345678", "email": "rahima@example.com"}


@pytest.fixture()
def client():
    with TestClient(app) as c:
        yield c


@pytest.mark.parametrize("raw,expected", [
    ("01712345678", "+8801712345678"),
    ("+880 1712-345678", "+8801712345678"),
    ("008801712345678", "+8801712345678"),
    ("1712345678", "+8801712345678"),
    ("+44 7911 123456", "+447911123456"),
    ("০১৭১২৩৪৫৬৭৮", "+8801712345678"),   # typed on a Bangla keyboard
    ("01212345678", None),      # not a Bangladeshi mobile prefix
    ("12345", None),
    ("call me", None),
    ("", None),
])
def test_normalize_phone(raw, expected):
    assert auth.normalize_phone(raw) == expected


def test_normalize_phone_other_country_default():
    assert auth.normalize_phone("07911 123456", "44") == "+447911123456"


@pytest.mark.parametrize("raw,ok", [("A@B.com ", True), ("a@b", False), ("no-at.com", False), ("", False)])
def test_normalize_email(raw, ok):
    assert (auth.normalize_email(raw) is not None) == ok


def test_signup_happy_path(client):
    token = signup(client)
    me = client.get("/me", headers=auth_headers(token)).json()
    assert me["user"]["phone"] == "+8801712345678" and me["user"]["email"] == "rahima@example.com"
    assert me["user"]["name"] == "Rahima Begum"
    assert me["user"]["phone_verified"] and me["user"]["email_verified"]
    assert me["entitlement"]["tier"] == "free" and me["entitlement"]["checks_left"] == config.FREE_CHECKS


def test_signup_rejects_bad_input(client):
    r = client.post("/auth/signup/start", json={**USER, "phone": "123"})
    assert r.status_code == 400 and r.json()["detail"]["code"] == "invalid_phone"
    r = client.post("/auth/signup/start", json={**USER, "email": "nope"})
    assert r.status_code == 400 and r.json()["detail"]["code"] == "invalid_email"
    r = client.post("/auth/signup/start", json={**USER, "name": "   "})
    assert r.status_code == 400 and r.json()["detail"]["code"] == "invalid_name"


def test_signup_duplicate_phone_or_email(client):
    signup(client)
    r = client.post("/auth/signup/start", json={**USER, "email": "other@example.com"})
    assert r.status_code == 409 and r.json()["detail"] == {"code": "account_exists", "field": "phone"}
    r = client.post("/auth/signup/start", json={**USER, "phone": "01812345678"})
    assert r.status_code == 409 and r.json()["detail"]["field"] == "email"


def test_signup_wrong_code_then_lockout(client):
    sent = client.post("/auth/signup/start", json=USER).json()["sent"]
    body = {**USER, "email_code": "000000" if sent["email"]["dev_code"] != "000000" else "111111",
            "sms_code": sent["sms"]["dev_code"]}
    for left in range(config.OTP_MAX_ATTEMPTS - 1, 0, -1):
        r = client.post("/auth/signup/verify", json=body)
        assert r.status_code == 400
        assert r.json()["detail"] == {"code": "code_wrong", "field": "email_code", "attempts_left": left}
    r = client.post("/auth/signup/verify", json=body)
    assert r.status_code == 429 and r.json()["detail"]["code"] == "too_many_attempts"
    # Even the right code is refused once locked.
    r = client.post("/auth/signup/verify", json={**body, "email_code": sent["email"]["dev_code"]})
    assert r.status_code == 429


def test_signup_requires_sms_code_when_sms_was_sent(client):
    sent = client.post("/auth/signup/start", json=USER).json()["sent"]
    r = client.post("/auth/signup/verify", json={**USER, "email_code": sent["email"]["dev_code"]})
    assert r.status_code == 400 and r.json()["detail"]["field"] == "sms_code"


def test_typo_in_sms_code_keeps_email_code_valid(client):
    # Found on the emulator: a wrong SMS code used to burn the correct email code, so the retry always failed.
    sent = client.post("/auth/signup/start", json=USER).json()["sent"]
    wrong = "000000" if sent["sms"]["dev_code"] != "000000" else "111111"
    r = client.post("/auth/signup/verify", json={**USER, "email_code": sent["email"]["dev_code"], "sms_code": wrong})
    assert r.status_code == 400 and r.json()["detail"]["field"] == "sms_code"
    r = client.post("/auth/signup/verify", json={**USER, "email_code": sent["email"]["dev_code"],
                                                 "sms_code": sent["sms"]["dev_code"]})
    assert r.status_code == 200, r.text


def test_codes_cannot_be_reused_after_signup(client):
    sent = client.post("/auth/signup/start", json=USER).json()["sent"]
    body = {**USER, "email_code": sent["email"]["dev_code"], "sms_code": sent["sms"]["dev_code"]}
    assert client.post("/auth/signup/verify", json=body).status_code == 200
    r = client.post("/auth/signup/verify", json=body)
    assert r.status_code == 400 and r.json()["detail"]["code"] == "code_expired"


def test_code_expires(client, clock):
    sent = client.post("/auth/signup/start", json=USER).json()["sent"]
    clock.advance(config.OTP_TTL_S + 1)
    r = client.post("/auth/signup/verify", json={**USER, "email_code": sent["email"]["dev_code"],
                                                 "sms_code": sent["sms"]["dev_code"]})
    assert r.status_code == 400 and r.json()["detail"]["code"] == "code_expired"


def test_resend_cooldown(client, clock):
    client.post("/auth/signup/start", json=USER)
    r = client.post("/auth/signup/resend?channel=email", json=USER)
    assert r.status_code == 429 and r.json()["detail"]["code"] == "resend_wait"
    assert 0 < r.json()["detail"]["retry_after"] <= config.OTP_RESEND_S
    clock.advance(config.OTP_RESEND_S + 1)
    r = client.post("/auth/signup/resend?channel=email", json=USER)
    assert r.status_code == 200 and "dev_code" in r.json()["sent"]["email"]


def test_only_newest_code_works(client, clock):
    first = client.post("/auth/signup/start", json=USER).json()["sent"]
    clock.advance(config.OTP_RESEND_S + 1)
    second = client.post("/auth/signup/resend?channel=email", json=USER).json()["sent"]
    if first["email"]["dev_code"] != second["email"]["dev_code"]:
        r = client.post("/auth/signup/verify", json={**USER, "email_code": first["email"]["dev_code"],
                                                     "sms_code": first["sms"]["dev_code"]})
        assert r.status_code == 400
    r = client.post("/auth/signup/verify", json={**USER, "email_code": second["email"]["dev_code"],
                                                 "sms_code": first["sms"]["dev_code"]})
    assert r.status_code == 200


def test_signup_without_sms_gateway_skips_phone_code(client, monkeypatch):
    # No SMS provider and no dev echo for SMS: only the email code is needed and the phone stays unverified.
    monkeypatch.setattr(auth, "can_send", lambda channel: channel == "email")
    r = client.post("/auth/signup/start", json=USER).json()
    assert r["channels"] == ["email"]
    r = client.post("/auth/signup/verify", json={**USER, "email_code": r["sent"]["email"]["dev_code"]})
    assert r.status_code == 200 and r.json()["user"]["phone_verified"] is False


def test_signup_unavailable_without_email(client, monkeypatch):
    monkeypatch.setattr(auth, "can_send", lambda channel: False)
    r = client.post("/auth/signup/start", json=USER)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "signup_unavailable"


@pytest.mark.parametrize("identifier,channel", [("01712345678", "sms"), ("Rahima@Example.com", "email")])
def test_login_by_phone_or_email(client, identifier, channel):
    signup(client)
    r = client.post("/auth/login/start", json={"identifier": identifier})
    assert r.status_code == 200 and r.json()["channel"] == channel
    r = client.post("/auth/login/verify", json={"identifier": identifier, "code": r.json()["dev_code"]},
                    headers={"X-Jachai-Device": "phone-2"})
    assert r.status_code == 200
    assert client.get("/me", headers=auth_headers(r.json()["token"], "phone-2")).status_code == 200


def test_bangla_digits_log_in_to_same_account(client):
    signup(client)
    r = client.post("/auth/login/start", json={"identifier": "০১৭১২ ৩৪৫৬৭৮"})
    assert r.status_code == 200
    bangla_code = "".join("০১২৩৪৫৬৭৮৯"[int(d)] for d in r.json()["dev_code"])
    r = client.post("/auth/login/verify", json={"identifier": "০১৭১২৩৪৫৬৭৮", "code": bangla_code})
    assert r.status_code == 200 and r.json()["user"]["name"] == USER["name"]


def test_login_send_to_email_instead(client):
    signup(client)
    r = client.post("/auth/login/start", json={"identifier": "01712345678", "channel": "email"})
    assert r.json()["channel"] == "email" and r.json()["sent_to"].endswith("@example.com")


def test_login_unknown_account(client):
    r = client.post("/auth/login/start", json={"identifier": "01999999999"})
    assert r.status_code == 404 and r.json()["detail"]["code"] == "no_account"


def test_logout_revokes_token(client):
    token = signup(client)
    assert client.post("/auth/logout", headers=auth_headers(token)).status_code == 200
    r = client.get("/me", headers=auth_headers(token))
    assert r.status_code == 401 and r.json()["detail"]["code"] == "session_expired"


def test_session_expires_after_inactivity(client, clock):
    token = signup(client)
    clock.advance(config.SESSION_DAYS * 86400 + 1)
    assert client.get("/me", headers=auth_headers(token)).status_code == 401


def test_missing_or_bad_token(client):
    assert client.get("/me").json()["detail"]["code"] == "login_required"
    assert client.get("/me", headers={"Authorization": "Bearer nope"}).status_code == 401
    r = client.post("/verify/text", json={"text": "hello there friends"})
    assert r.status_code == 401


def test_delete_account(client):
    token = signup(client, plan="trial")
    h = auth_headers(token)
    code = client.post("/me/delete/start", headers=h).json()["dev_code"]
    r = client.post("/me/delete", json={"code": "999999" if code != "999999" else "888888"}, headers=h)
    assert r.status_code == 400
    assert client.post("/me/delete", json={"code": code}, headers=h).json()["status"] == "deleted"
    assert client.get("/me", headers=h).status_code == 401
    # The phone and email are free again, but this device's trial is not.
    token2 = signup(client)
    me = client.get("/me", headers=auth_headers(token2)).json()
    assert me["entitlement"]["trial_available"] is False


def test_ip_rate_limit(client, monkeypatch):
    monkeypatch.setattr(auth, "IP_LIMIT_PER_HOUR", 2)
    for i in range(2):
        r = client.post("/auth/signup/start", json={**USER, "phone": f"0171234567{i}", "email": f"u{i}@example.com"})
        assert r.status_code == 200
    r = client.post("/auth/signup/start", json={**USER, "phone": "01712345679", "email": "u9@example.com"})
    assert r.status_code == 429 and r.json()["detail"]["code"] == "rate_limited"


def test_production_refuses_dev_echo(monkeypatch):
    monkeypatch.setattr(config, "APP_ENV", "production")
    monkeypatch.setattr(config, "OTP_SECRET", "x")
    assert any("OTP_DEV_ECHO" in p for p in config.check_startup())
    monkeypatch.setattr(config, "OTP_DEV_ECHO", False)
    assert config.check_startup() == []


# ---------------------------------------------------------------- one contact only

EMAIL_ONLY = {"name": "Rahima Begum", "email": "rahima@example.com"}
PHONE_ONLY = {"name": "Rahima Begum", "phone": "01712345678"}


def test_signup_with_email_only_sends_only_email_code(client):
    r = client.post("/auth/signup/start", json=EMAIL_ONLY).json()
    assert r["channels"] == ["email"] and r["phone"] is None
    r = client.post("/auth/signup/verify", json={**EMAIL_ONLY, "email_code": r["sent"]["email"]["dev_code"]})
    assert r.status_code == 200
    user = r.json()["user"]
    assert user["phone"] is None and user["email"] == "rahima@example.com" and user["email_verified"]


def test_signup_with_phone_only_sends_only_sms_code(client):
    r = client.post("/auth/signup/start", json=PHONE_ONLY).json()
    assert r["channels"] == ["sms"] and r["email"] is None
    bad = client.post("/auth/signup/verify", json=PHONE_ONLY)
    assert bad.status_code == 400
    r = client.post("/auth/signup/verify", json={**PHONE_ONLY, "sms_code": r["sent"]["sms"]["dev_code"]})
    assert r.status_code == 200
    user = r.json()["user"]
    assert user["email"] is None and user["phone"] == "+8801712345678" and user["phone_verified"]
    assert not user["email_verified"]


def test_signup_needs_phone_or_email(client):
    r = client.post("/auth/signup/start", json={"name": "Rahima Begum"})
    assert r.status_code == 400 and r.json()["detail"]["code"] == "missing_contact"


def test_phone_only_signup_needs_sms(client, monkeypatch):
    monkeypatch.setattr(auth, "can_send", lambda channel: channel == "email")
    r = client.post("/auth/signup/start", json=PHONE_ONLY)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "channel_unavailable"


def test_phone_only_account_logs_in_and_deletes_by_sms(client):
    sent = client.post("/auth/signup/start", json=PHONE_ONLY).json()["sent"]
    token = client.post("/auth/signup/verify", json={**PHONE_ONLY, "sms_code": sent["sms"]["dev_code"]}).json()["token"]
    # Asking for email falls back to the only channel the account has.
    r = client.post("/auth/login/start", json={"identifier": "01712345678", "channel": "email"}).json()
    assert r["channel"] == "sms"
    r = client.post("/auth/login/verify", json={"identifier": "01712345678", "code": r["dev_code"]})
    assert r.status_code == 200
    h = auth_headers(token)
    d = client.post("/me/delete/start", headers=h).json()
    assert d["channel"] == "sms"
    assert client.post("/me/delete", json={"code": d["dev_code"]}, headers=h).json()["status"] == "deleted"


def test_email_only_account_logs_in(client):
    sent = client.post("/auth/signup/start", json=EMAIL_ONLY).json()["sent"]
    client.post("/auth/signup/verify", json={**EMAIL_ONLY, "email_code": sent["email"]["dev_code"]})
    r = client.post("/auth/login/start", json={"identifier": "rahima@example.com", "channel": "sms"}).json()
    assert r["channel"] == "email"
