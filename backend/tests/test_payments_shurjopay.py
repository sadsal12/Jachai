"""shurjoPay gateway: same guarantees as SSLCommerz (verified by the gateway's API, exact amount, settled once)."""
import pytest
from fastapi.testclient import TestClient

from app import config, db, payments
from app.main import app
from conftest import auth_headers, signup


class ShurjoPay:
    """Stands in for shurjoPay: records payment requests and answers verification calls."""

    def __init__(self):
        self.requests = []
        self.orders = {}  # sp_order_id -> verification response
        self.verify_calls = 0
        self.pay_response = None

    def pay(self, body):
        self.requests.append(body)
        if self.pay_response is not None:
            return self.pay_response
        sp_id = f"SP{len(self.requests)}"
        self.orders[sp_id] = {"order_id": sp_id, "customer_order_id": body["order_id"], "currency": "BDT",
                              "amount": f"{body['amount']:.4f}", "sp_code": "1068", "sp_message": "initiated"}
        return {"checkout_url": f"https://sandbox.securepay.shurjopayment.com/spaycheckout/?order_id={sp_id}",
                "sp_order_id": sp_id, "transactionStatus": "Initiated"}

    def verify(self, sp_id):
        self.verify_calls += 1
        return self.orders.get(sp_id, {})

    def set(self, sp_id, **fields):
        self.orders[sp_id].update(fields)


@pytest.fixture()
def sp(monkeypatch):
    g = ShurjoPay()
    monkeypatch.setattr(config, "PAYMENT_PROVIDER", "shurjopay")
    monkeypatch.setattr(config, "SP_USERNAME", "sp_user")
    monkeypatch.setattr(config, "SP_PASSWORD", "sp_pass")
    monkeypatch.setattr(config, "SP_PREFIX", "JCH")
    monkeypatch.setattr(config, "PUBLIC_BASE_URL", "https://api.example.com")
    monkeypatch.setattr(payments, "_sp_pay_request", g.pay)
    monkeypatch.setattr(payments, "_sp_verify_request", g.verify)
    return g


@pytest.fixture()
def client():
    with TestClient(app) as c:
        yield c


def start(client, h, plan="monthly"):
    r = client.post("/pay/init", json={"plan": plan}, headers=h)
    assert r.status_code == 200, r.text
    return r.json()


def test_init_sends_account_details(client, sp):
    h = auth_headers(signup(client))
    r = start(client, h, "yearly")
    assert r["gateway_url"].startswith("https://sandbox.securepay.shurjopayment.com/") and r["sandbox"] is True
    body = sp.requests[0]
    assert body["amount"] == 1200.0 and body["currency"] == "BDT" and body["order_id"] == r["tran_id"]
    assert body["customer_phone"] == "01712345678" and body["customer_email"] == "rahima@example.com"
    assert body["return_url"] == "https://api.example.com/pay/sp/return"
    assert body["cancel_url"] == "https://api.example.com/pay/sp/cancel"
    assert client.get("/pay/plans").json()["provider"] == "shurjopay"
    assert client.get("/me", headers=h).json()["entitlement"]["sandbox"] is True


def test_loopback_base_uses_the_tunnel_host(client, sp, monkeypatch):
    """A phone elsewhere can't reach 127.0.0.1: send it back to the host it used (the tunnel)."""
    monkeypatch.setattr(config, "PUBLIC_BASE_URL", "http://127.0.0.1:8000")
    h = auth_headers(signup(client))
    client.post("/pay/init", json={"plan": "monthly"},
                headers={**h, "host": "abc-def.trycloudflare.com", "x-forwarded-proto": "https"})
    assert sp.requests[-1]["return_url"] == "https://abc-def.trycloudflare.com/pay/sp/return"
    monkeypatch.setattr(config, "PUBLIC_BASE_URL", "auto")
    client.post("/pay/init", json={"plan": "monthly"}, headers={**h, "host": "10.0.2.2:8000"})
    assert sp.requests[-1]["return_url"] == "http://10.0.2.2:8000/pay/sp/return"


def test_needs_credentials(client, sp, monkeypatch):
    h = auth_headers(signup(client))
    monkeypatch.setattr(config, "SP_PASSWORD", "")
    assert client.get("/pay/plans").json()["configured"] is False
    r = client.post("/pay/init", json={"plan": "monthly"}, headers=h)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "payments_unavailable"


def test_gateway_refuses_session(client, sp):
    sp.pay_response = {"message": "Invalid credentials"}
    h = auth_headers(signup(client))
    r = client.post("/pay/init", json={"plan": "monthly"}, headers=h)
    assert r.status_code == 502 and r.json()["detail"]["code"] == "gateway_unavailable"


def test_paid_return_grants_premium_once(client, sp, clock):
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]
    sp.set("SP1", sp_code="1000", sp_message="Success")
    r = client.get("/pay/sp/return", params={"order_id": "SP1"})
    assert "jachai://pay/result?status=success" in r.text and tran in r.text
    client.get("/pay/sp/return", params={"order_id": "SP1"})
    st = client.get("/me", headers=h).json()["entitlement"]
    assert st["tier"] == "premium" and st["expires_at"] == pytest.approx(clock.t + 30 * 86400)  # not 60
    assert sp.verify_calls == 1  # already paid: no more verification calls


def test_status_check_settles_when_browser_never_returned(client, sp):
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]
    assert client.get(f"/pay/status/{tran}", headers=h).json()["payment"]["status"] == "pending"
    sp.set("SP1", sp_code="1000")
    r = client.get(f"/pay/status/{tran}", headers=h).json()
    assert r["payment"]["status"] == "paid" and r["entitlement"]["tier"] == "premium"


@pytest.mark.parametrize("tamper", [
    {"amount": "1.0000"},                    # paid less than the plan price
    {"currency": "USD"},
    {"customer_order_id": "SOMEONE_ELSES"},  # a real payment for another order
])
def test_tampered_payment_rejected(client, sp, tamper):
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]
    sp.set("SP1", sp_code="1000", **tamper)
    assert "status=failed" in client.get("/pay/sp/return", params={"order_id": "SP1"}).text
    assert client.get(f"/pay/status/{tran}", headers=h).json()["payment"]["status"] == "invalid"
    assert client.get("/me", headers=h).json()["entitlement"]["tier"] == "free"


def test_unknown_or_forged_order(client, sp):
    h = auth_headers(signup(client))
    start(client, h)
    assert "status=failed" in client.get("/pay/sp/return", params={"order_id": "MADE_UP"}).text
    assert "status=failed" in client.get("/pay/sp/return").text
    assert client.get("/me", headers=h).json()["entitlement"]["tier"] == "free"


def test_unfinished_return_stays_pending(client, sp):
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]
    assert "status=pending" in client.get("/pay/sp/return", params={"order_id": "SP1"}).text
    assert client.get(f"/pay/status/{tran}", headers=h).json()["payment"]["status"] == "pending"


@pytest.mark.parametrize("code,expected", [("1002", "cancelled"), ("1001", "failed")])
def test_declined_or_cancelled_at_gateway(client, sp, code, expected):
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]
    sp.set("SP1", sp_code=code)
    assert f"status={expected}" in client.get("/pay/sp/return", params={"order_id": "SP1"}).text
    assert client.get(f"/pay/status/{tran}", headers=h).json()["payment"]["status"] == expected


def test_cancel_link_cannot_undo_a_real_payment(client, sp):
    h = auth_headers(signup(client))
    t1 = start(client, h)["tran_id"]
    t2 = start(client, h)["tran_id"]
    assert "status=cancelled" in client.get("/pay/sp/cancel", params={"order_id": "SP1"}).text
    assert client.get(f"/pay/status/{t1}", headers=h).json()["payment"]["status"] == "cancelled"
    sp.set("SP2", sp_code="1000")
    assert "status=success" in client.get("/pay/sp/cancel", params={"order_id": "SP2"}).text
    assert client.get(f"/pay/status/{t2}", headers=h).json()["payment"]["status"] == "paid"


def test_verification_outage_leaves_payment_pending(client, sp, monkeypatch):
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]

    def down(_):
        raise ConnectionError("gateway down")

    monkeypatch.setattr(payments, "_sp_verify_request", down)
    assert "status=pending" in client.get("/pay/sp/return", params={"order_id": "SP1"}).text
    monkeypatch.setattr(payments, "_sp_verify_request", sp.verify)
    sp.set("SP1", sp_code="1000")
    assert client.get(f"/pay/status/{tran}", headers=h).json()["payment"]["status"] == "paid"


def test_foreign_phone_and_bangladeshi_phone_formats():
    assert payments._local_phone("+8801712345678") == "01712345678"
    assert payments._local_phone("+447911123456") == "447911123456"


def test_sslcommerz_callbacks_ignore_shurjopay_orders(client, sp, monkeypatch):
    """A forged SSLCommerz callback can't settle a shurjoPay order or overwrite its reference."""
    calls = []
    monkeypatch.setattr(payments, "_validate_request", lambda v: calls.append(v) or {"status": "INVALID"})
    h = auth_headers(signup(client))
    tran = start(client, h)["tran_id"]
    client.post("/pay/success", data={"tran_id": tran, "val_id": "junk"})
    client.post("/pay/ipn", data={"tran_id": tran, "val_id": "junk"})
    assert calls == []
    row = db.one("SELECT status, val_id FROM payments WHERE tran_id=?", tran)
    assert row["status"] == "pending" and row["val_id"] == "sp:SP1"
    sp.set("SP1", sp_code="1000")
    assert "status=success" in client.get("/pay/sp/return", params={"order_id": "SP1"}).text
