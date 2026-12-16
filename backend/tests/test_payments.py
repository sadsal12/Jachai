import pytest
from fastapi.testclient import TestClient

from app import config, db, payments
from app.main import app
from conftest import auth_headers, signup


class Gateway:
    """Stands in for SSLCommerz: records sessions and answers validation calls."""

    def __init__(self):
        self.sessions = []
        self.validations = {}  # val_id -> response
        self.validate_calls = 0
        self.session_response = None

    def session(self, form):
        self.sessions.append(form)
        return self.session_response or {"status": "SUCCESS",
                                         "GatewayPageURL": f"https://sandbox.sslcommerz.com/pay/{form['tran_id']}"}

    def validate(self, val_id):
        self.validate_calls += 1
        return self.validations.get(val_id, {"status": "INVALID_TRANSACTION"})

    def paid(self, tran_id, amount, val_id="VAL1", currency="BDT", status="VALID"):
        self.validations[val_id] = {"status": status, "tran_id": tran_id, "amount": f"{amount:.2f}",
                                    "currency_type": currency}
        return val_id


@pytest.fixture()
def gateway(monkeypatch):
    g = Gateway()
    monkeypatch.setattr(config, "SSLCZ_STORE_ID", "test_store")
    monkeypatch.setattr(config, "SSLCZ_STORE_PASS", "test_pass")
    monkeypatch.setattr(config, "PUBLIC_BASE_URL", "https://api.example.com")
    monkeypatch.setattr(payments, "_session_request", g.session)
    monkeypatch.setattr(payments, "_validate_request", g.validate)
    return g


@pytest.fixture()
def client():
    with TestClient(app) as c:
        yield c


def start(client, h, plan="monthly"):
    r = client.post("/pay/init", json={"plan": plan}, headers=h)
    assert r.status_code == 200, r.text
    return r.json()["tran_id"]


def test_init_sends_account_details(client, gateway):
    h = auth_headers(signup(client))
    r = client.post("/pay/init", json={"plan": "yearly"}, headers=h).json()
    assert r["gateway_url"].startswith("https://sandbox.sslcommerz.com/") and r["sandbox"] is True
    form = gateway.sessions[0]
    assert form["total_amount"] == "1200.00" and form["currency"] == "BDT"
    assert form["cus_phone"] == "+8801712345678" and form["cus_email"] == "rahima@example.com"
    assert form["success_url"] == "https://api.example.com/pay/success"
    assert form["ipn_url"] == "https://api.example.com/pay/ipn"


def test_init_needs_login_valid_plan_and_config(client, gateway, monkeypatch):
    assert client.post("/pay/init", json={"plan": "monthly"}).status_code == 401
    h = auth_headers(signup(client))
    assert client.post("/pay/init", json={"plan": "lifetime"}, headers=h).status_code == 400
    monkeypatch.setattr(config, "SSLCZ_STORE_ID", "")
    r = client.post("/pay/init", json={"plan": "monthly"}, headers=h)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "payments_unavailable"


def test_gateway_refuses_session(client, gateway):
    gateway.session_response = {"status": "FAILED", "failedreason": "Store Credential Error"}
    h = auth_headers(signup(client))
    r = client.post("/pay/init", json={"plan": "monthly"}, headers=h)
    assert r.status_code == 502 and r.json()["detail"]["code"] == "gateway_unavailable"


def test_success_grants_premium(client, gateway, clock):
    h = auth_headers(signup(client))
    tran = start(client, h)
    val = gateway.paid(tran, 149)
    r = client.post("/pay/success", data={"tran_id": tran, "val_id": val, "status": "VALID"})
    assert r.status_code == 200 and "jachai://pay/result?status=success" in r.text
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["tier"] == "premium" and st["plan"] == "monthly"
    assert st["expires_at"] == pytest.approx(clock.t + 30 * 86400)
    assert client.get(f"/pay/status/{tran}", headers=h).json()["payment"]["status"] == "paid"


def test_ipn_and_success_settle_once(client, gateway, clock):
    h = auth_headers(signup(client))
    tran = start(client, h)
    val = gateway.paid(tran, 149)
    assert client.post("/pay/ipn", data={"tran_id": tran, "val_id": val, "status": "VALID"}).json()["status"] == "paid"
    client.post("/pay/success", data={"tran_id": tran, "val_id": val})
    client.post("/pay/ipn", data={"tran_id": tran, "val_id": val, "status": "VALID"})
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["expires_at"] == pytest.approx(clock.t + 30 * 86400)  # not 60 or 90 days
    assert gateway.validate_calls == 1  # already paid: no more validation calls


@pytest.mark.parametrize("tamper", [
    {"amount": 1.0},                 # paid less than the plan price
    {"currency": "USD"},
    {"status": "INVALID_TRANSACTION"},
    {"tran_id": "SOMEONE_ELSES"},    # a valid payment for another transaction
])
def test_tampered_payment_rejected(client, gateway, tamper):
    h = auth_headers(signup(client))
    tran = start(client, h)
    gateway.paid(tamper.get("tran_id", tran), tamper.get("amount", 149), currency=tamper.get("currency", "BDT"),
                 status=tamper.get("status", "VALID"))
    r = client.post("/pay/success", data={"tran_id": tran, "val_id": "VAL1"})
    assert "status=failed" in r.text
    assert client.get("/me", headers=h).json()["entitlement"]["tier"] == "free"


def test_forged_success_without_validation(client, gateway):
    h = auth_headers(signup(client))
    tran = start(client, h)
    r = client.post("/pay/success", data={"tran_id": tran, "val_id": "made-up", "status": "VALID"})
    assert "status=failed" in r.text
    assert client.get("/me", headers=h).json()["entitlement"]["tier"] == "free"


def test_fail_and_cancel(client, gateway):
    h = auth_headers(signup(client))
    t1, t2 = start(client, h), start(client, h)
    assert "status=failed" in client.post("/pay/fail", data={"tran_id": t1}).text
    assert "status=cancelled" in client.post("/pay/cancel", data={"tran_id": t2}).text
    assert client.get(f"/pay/status/{t1}", headers=h).json()["payment"]["status"] == "failed"
    assert client.get(f"/pay/status/{t2}", headers=h).json()["payment"]["status"] == "cancelled"
    assert client.get("/me", headers=h).json()["entitlement"]["tier"] == "free"


def test_validation_outage_leaves_payment_pending(client, gateway, monkeypatch):
    h = auth_headers(signup(client))
    tran = start(client, h)

    def down(_):
        raise ConnectionError("gateway down")

    monkeypatch.setattr(payments, "_validate_request", down)
    r = client.post("/pay/success", data={"tran_id": tran, "val_id": "VAL1"})
    assert "status=pending" in r.text
    # The IPN arrives later, when validation works again.
    monkeypatch.setattr(payments, "_validate_request", gateway.validate)
    gateway.paid(tran, 149)
    assert client.post("/pay/ipn", data={"tran_id": tran, "val_id": "VAL1"}).json()["status"] == "paid"


def test_renewal_stacks_and_expiry_falls_back(client, gateway, clock):
    h = auth_headers(signup(client, plan="trial"))
    tran = start(client, h)
    client.post("/pay/success", data={"tran_id": tran, "val_id": gateway.paid(tran, 149, "V1")})
    # Paid during the 7-day trial: the 30 days start when the trial ends.
    expected = clock.t + (config.TRIAL_DAYS + 30) * 86400
    assert client.get("/me", headers=h).json()["entitlement"]["expires_at"] == pytest.approx(expected)
    clock.advance((config.TRIAL_DAYS + 30) * 86400 + 1)
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["tier"] == "expired" and st["checks_left"] == config.FREE_CHECKS
    tran2 = start(client, h, "yearly")
    client.post("/pay/success", data={"tran_id": tran2, "val_id": gateway.paid(tran2, 1200, "V2")})
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["tier"] == "premium" and st["expires_at"] == pytest.approx(clock.t + 365 * 86400)


def test_premium_follows_account_to_new_phone(client, gateway):
    h = auth_headers(signup(client, device="old-phone"), "old-phone")
    tran = start(client, h)
    client.post("/pay/success", data={"tran_id": tran, "val_id": gateway.paid(tran, 149)})
    code = client.post("/auth/login/start", json={"identifier": "rahima@example.com"}).json()["dev_code"]
    token = client.post("/auth/login/verify", json={"identifier": "rahima@example.com", "code": code},
                        headers={"X-Jachai-Device": "new-phone"}).json()["token"]
    assert client.get("/me", headers=auth_headers(token, "new-phone")).json()["entitlement"]["tier"] == "premium"


def test_payment_status_is_private(client, gateway):
    a = auth_headers(signup(client))
    b = auth_headers(signup(client, phone="01812345678", email="b@example.com", device="d2"), "d2")
    tran = start(client, a)
    assert client.get(f"/pay/status/{tran}", headers=b).status_code == 404


def test_deleted_account_payment_rows_kept_anonymous(client, gateway):
    h = auth_headers(signup(client))
    tran = start(client, h)
    client.post("/pay/success", data={"tran_id": tran, "val_id": gateway.paid(tran, 149)})
    code = client.post("/me/delete/start", headers=h).json()["dev_code"]
    client.post("/me/delete", json={"code": code}, headers=h)
    row = db.one("SELECT user_id, status, amount FROM payments WHERE tran_id=?", tran)
    assert row["user_id"] is None and row["status"] == "paid" and row["amount"] == 149


def test_return_page_escapes_input(client, gateway):
    r = client.post("/pay/fail", data={"tran_id": '"><script>alert(1)</script>'})
    assert "<script>alert(1)" not in r.text
