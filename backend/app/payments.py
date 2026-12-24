"""Premium purchases through SSLCommerz or shurjoPay (PAYMENT_PROVIDER; sandbox by default, no real money).

SSLCommerz: app -> POST /pay/init -> GatewayPageURL opened in a browser tab -> customer pays -> SSLCommerz posts
to /pay/success (browser) and /pay/ipn (server-to-server) -> we confirm with the validation API, check the amount,
extend the subscription once -> the success page sends the browser back to the app (jachai://pay/result).

shurjoPay: app -> POST /pay/init -> checkout_url (bKash, Nagad, Rocket, cards, internet banking) -> shurjoPay sends
the browser to /pay/sp/return or /pay/sp/cancel with ?order_id= -> we ask shurjoPay's verification API, check the
amount, extend once -> same return page.

Nothing from the browser is trusted: a payment counts only after the gateway's own API confirms it for our
tran_id with the exact plan amount. Settling is idempotent so repeated callbacks never extend twice.
"""
import html
import logging
import secrets
import time
from typing import Optional
from urllib.parse import urlencode, urlsplit

import httpx
from fastapi import APIRouter, Depends, Request
from fastapi.responses import HTMLResponse
from pydantic import BaseModel

from . import config, db, entitlements
from .auth import Caller, fail, require_user

log = logging.getLogger(__name__)
router = APIRouter(prefix="/pay", tags=["payments"])

PLANS = {
    "monthly": {"amount": 149.0, "days": 30, "name": "Jachai Premium - 1 month"},
    "yearly": {"amount": 1200.0, "days": 365, "name": "Jachai Premium - 1 year"},
}
CURRENCY = "BDT"


# A gateway that can't be reached should fail fast: the person is looking at a spinner.
_TIMEOUT = httpx.Timeout(20.0, connect=8.0)

def gateway_base() -> str:
    return "https://sandbox.sslcommerz.com" if config.SSLCZ_SANDBOX else "https://securepay.sslcommerz.com"


def configured() -> bool:
    if not config.PUBLIC_BASE_URL:
        return False
    if config.PAYMENT_PROVIDER == "shurjopay":
        return bool(config.SP_USERNAME and config.SP_PASSWORD)
    if config.PAYMENT_PROVIDER == "sslcommerz":
        return bool(config.SSLCZ_STORE_ID and config.SSLCZ_STORE_PASS)
    return False


_LOCAL_HOSTS = {"127.0.0.1", "localhost", "0.0.0.0", "::1"}


def return_base(request: Request) -> str:
    """Where the gateway sends the browser back to.

    PUBLIC_BASE_URL wins when it is a real address. When it is a loopback address (or "auto"), a phone
    elsewhere could never reach it, so use the address the phone itself used to reach us, e.g. the
    Cloudflare tunnel host. Quick-tunnel URLs change on every start, so this saves editing .env each time.
    """
    base = config.PUBLIC_BASE_URL
    if base.lower() != "auto" and (urlsplit(base).hostname or "") not in _LOCAL_HOSTS:
        return base
    host = (request.headers.get("x-forwarded-host") or request.headers.get("host") or "").split(",")[0].strip()
    if not host:
        return base
    proto = (request.headers.get("x-forwarded-proto") or request.url.scheme).split(",")[0].strip()
    return f"{proto}://{host}"


def sp_base() -> str:
    return "https://sandbox.shurjopayment.com" if config.SP_SANDBOX else "https://engine.shurjopayment.com"


# Network calls are separate functions so tests can replace them.
def _session_request(form: dict) -> dict:
    r = httpx.post(f"{gateway_base()}/gwprocess/v4/api.php", data=form, timeout=_TIMEOUT)
    r.raise_for_status()
    return r.json()


def _validate_request(val_id: str) -> dict:
    r = httpx.get(f"{gateway_base()}/validator/api/validationserverAPI.php", timeout=_TIMEOUT, params={
        "val_id": val_id, "store_id": config.SSLCZ_STORE_ID, "store_passwd": config.SSLCZ_STORE_PASS, "format": "json",
    })
    r.raise_for_status()
    return r.json()


def _sp_token() -> dict:
    """A shurjoPay bearer token ({token, store_id, ...}); it lasts 15 minutes, so one is fetched per call."""
    r = httpx.post(f"{sp_base()}/api/get_token", timeout=_TIMEOUT,
                   json={"username": config.SP_USERNAME, "password": config.SP_PASSWORD})
    r.raise_for_status()
    res = r.json()
    if not res.get("token"):
        raise RuntimeError(f"shurjoPay login refused: {res.get('message')}")
    return res


def _sp_pay_request(body: dict) -> dict:
    auth = _sp_token()
    body = {**body, "token": auth["token"], "store_id": auth["store_id"]}
    r = httpx.post(f"{sp_base()}/api/secret-pay", json=body, timeout=_TIMEOUT,
                   headers={"Authorization": f"Bearer {auth['token']}"})
    r.raise_for_status()
    return r.json()


def _sp_verify_request(sp_order_id: str) -> dict:
    auth = _sp_token()
    r = httpx.post(f"{sp_base()}/api/verification", json={"order_id": sp_order_id}, timeout=_TIMEOUT,
                   headers={"Authorization": f"Bearer {auth['token']}"})
    r.raise_for_status()
    res = r.json()
    return (res[0] if res else {}) if isinstance(res, list) else res


# ---------------------------------------------------------------- core

def settle(tran_id: str, val_id: str) -> str:
    """Validates a payment with SSLCommerz and grants Premium once. Returns the payment's final status."""
    pay = db.one("SELECT * FROM payments WHERE tran_id=?", tran_id)
    if pay is None:
        log.warning("settle: unknown tran_id %s", tran_id)
        return "unknown"
    if pay["status"] == "paid":
        return "paid"
    if (pay["val_id"] or "").startswith(_SP_REF):
        log.warning("settle: %s is a shurjoPay order; SSLCommerz callback ignored", tran_id)
        return pay["status"]
    try:
        v = _validate_request(val_id)
    except Exception as exc:
        log.warning("validation call failed for %s: %r", tran_id, exc)
        return pay["status"]  # stays pending; the IPN or a later success call can settle it
    ok = (v.get("status") in ("VALID", "VALIDATED") and v.get("tran_id") == tran_id
          and (v.get("currency_type") or v.get("currency")) == pay["currency"]
          and _amount(v.get("amount")) == pay["amount"])
    if not ok:
        log.warning("payment %s failed validation: status=%s amount=%s", tran_id, v.get("status"), v.get("amount"))
        with db.tx() as c:
            c.execute("UPDATE payments SET status='invalid', val_id=? WHERE tran_id=? AND status='pending'",
                      (val_id, tran_id))
        return "invalid"
    return _grant(pay, val_id)


def _grant(pay, ref: str) -> str:
    """Marks a confirmed payment paid and extends Premium, exactly once."""
    tran_id = pay["tran_id"]
    days = PLANS[pay["plan"]]["days"]
    with db.tx() as c:
        # Re-check inside the lock: the browser callback and the IPN can arrive together.
        cur = c.execute("UPDATE payments SET status='paid', val_id=?, paid_at=? WHERE tran_id=? AND status!='paid'",
                        (ref, db.now(), tran_id))
        if cur.rowcount == 0:
            return "paid"
        if pay["user_id"] is None:
            return "paid"  # account deleted while paying; nothing to extend
        now = db.now()
        sub = c.execute("SELECT expires_at FROM subscriptions WHERE user_id=?", (pay["user_id"],)).fetchone()
        start = max(now, sub["expires_at"]) if sub else now  # renewing early adds to the time left
        c.execute("INSERT INTO subscriptions(user_id, plan, expires_at, last_tran_id) VALUES (?,?,?,?) "
                  "ON CONFLICT(user_id) DO UPDATE SET plan=excluded.plan, expires_at=excluded.expires_at, "
                  "last_tran_id=excluded.last_tran_id",
                  (pay["user_id"], pay["plan"], start + days * 86400, tran_id))
    log.info("payment %s settled: %s", tran_id, pay["plan"])
    return "paid"


# shurjoPay sp_code values: 1000 paid; 1068 initiated (customer hasn't finished); 1002 cancelled; others failed.
SP_PAID, SP_INITIATED, SP_CANCELLED = "1000", "1068", "1002"
_SP_REF = "sp:"  # payments.val_id prefix for a shurjoPay order id (SSLCommerz val_ids are stored bare)


def settle_sp(sp_order_id: str) -> tuple[str, str]:
    """Confirms a shurjoPay order with its verification API and grants Premium once.
    Returns (status, tran_id); status is paid, pending, cancelled, failed, invalid or unknown."""
    pay = db.one("SELECT * FROM payments WHERE val_id=?", _SP_REF + sp_order_id) if sp_order_id else None
    if pay is None:
        log.warning("settle_sp: unknown order %s", sp_order_id)
        return "unknown", ""
    tran_id = pay["tran_id"]
    if pay["status"] == "paid":
        return "paid", tran_id
    try:
        v = _sp_verify_request(sp_order_id)
    except Exception as exc:
        log.warning("shurjoPay verification failed for %s: %r", tran_id, exc)
        return "pending", tran_id  # a later return or status check can settle it
    code = str(v.get("sp_code", ""))
    if code == SP_INITIATED:
        return "pending", tran_id
    if code == SP_PAID:
        ok = (v.get("order_id") == sp_order_id and v.get("customer_order_id") == tran_id
              and v.get("currency") == pay["currency"] and _amount(v.get("amount")) == pay["amount"])
        if ok:
            return _grant(pay, _SP_REF + sp_order_id), tran_id
        log.warning("shurjoPay order %s failed checks: amount=%s currency=%s", tran_id, v.get("amount"),
                    v.get("currency"))
        _close(tran_id, "invalid")
        return "invalid", tran_id
    status = "cancelled" if code == SP_CANCELLED else "failed"
    log.info("shurjoPay order %s not paid: %s %s", tran_id, code, v.get("sp_message"))
    _close(tran_id, status)
    return status, tran_id


# Gateways insist on both; an account may have only one. The payer confirms their own details on the gateway page.
NO_EMAIL = "no-reply@jachai.app"
NO_PHONE = "+8801700000000"


def _local_phone(e164: str) -> str:
    """shurjoPay wants an 11-digit Bangladeshi number (01XXXXXXXXX); other countries go as plain digits."""
    digits = "".join(ch for ch in (e164 or "") if ch.isdigit())
    return "0" + digits[3:] if digits.startswith("880") and len(digits) == 13 else digits


def _amount(raw) -> Optional[float]:
    try:
        return round(float(raw), 2)
    except (TypeError, ValueError):
        return None


def _close(tran_id: str, status: str):
    with db.tx() as c:
        c.execute("UPDATE payments SET status=? WHERE tran_id=? AND status='pending'", (status, tran_id))


# ---------------------------------------------------------------- endpoints

class PayInit(BaseModel):
    plan: str


@router.get("/plans")
def plans():
    return {"currency": CURRENCY, "sandbox": config.payment_sandbox(), "configured": configured(),
            "provider": config.PAYMENT_PROVIDER,
            "plans": [{"id": k, "amount": v["amount"], "days": v["days"]} for k, v in PLANS.items()]}


@router.post("/init")
def init(body: PayInit, request: Request, caller: Caller = Depends(require_user)):
    plan = PLANS.get(body.plan)
    if plan is None:
        fail(400, "invalid_plan")
    if not configured():
        fail(503, "payments_unavailable")
    u = caller.user
    tran_id = f"JCH{int(time.time())}{secrets.token_hex(4).upper()}"
    with db.tx() as c:
        c.execute("INSERT INTO payments(tran_id, user_id, plan, amount, currency, status, created_at) "
                  "VALUES (?,?,?,?,?,'pending',?)", (tran_id, caller.id, body.plan, plan["amount"], CURRENCY, db.now()))
    base = return_base(request)
    if config.PAYMENT_PROVIDER == "shurjopay":
        return _init_shurjopay(tran_id, plan, u, base, request.client.host if request.client else "127.0.0.1")
    form = {
        "store_id": config.SSLCZ_STORE_ID, "store_passwd": config.SSLCZ_STORE_PASS,
        "total_amount": f"{plan['amount']:.2f}", "currency": CURRENCY, "tran_id": tran_id,
        "success_url": f"{base}/pay/success", "fail_url": f"{base}/pay/fail",
        "cancel_url": f"{base}/pay/cancel", "ipn_url": f"{base}/pay/ipn",
        "cus_name": u["name"] or "Jachai user", "cus_email": u["email"] or NO_EMAIL, "cus_phone": u["phone"] or NO_PHONE,
        "cus_add1": "N/A", "cus_city": "N/A", "cus_country": "Bangladesh",
        "shipping_method": "NO", "num_of_item": 1,
        "product_name": plan["name"], "product_category": "Subscription", "product_profile": "non-physical-goods",
        "value_a": str(caller.id),
    }
    try:
        res = _session_request(form)
    except Exception as exc:
        log.warning("gateway session failed: %r", exc)
        _close(tran_id, "failed")
        fail(502, "gateway_unavailable")
    url = res.get("GatewayPageURL")
    if res.get("status") != "SUCCESS" or not url:
        log.warning("gateway refused session: %s", res.get("failedreason"))
        _close(tran_id, "failed")
        fail(502, "gateway_unavailable")
    return {"tran_id": tran_id, "gateway_url": url, "amount": plan["amount"], "currency": CURRENCY,
            "sandbox": config.SSLCZ_SANDBOX}


def _init_shurjopay(tran_id: str, plan: dict, u, base: str, client_ip: str) -> dict:
    body = {
        "prefix": config.SP_PREFIX or "JCH", "currency": CURRENCY, "amount": plan["amount"], "order_id": tran_id,
        "return_url": f"{base}/pay/sp/return", "cancel_url": f"{base}/pay/sp/cancel", "client_ip": client_ip,
        "customer_name": u["name"] or "Jachai user", "customer_phone": _local_phone(u["phone"] or NO_PHONE),
        "customer_email": u["email"] or NO_EMAIL, "customer_address": "N/A", "customer_city": "Dhaka",
        "customer_state": "Dhaka", "customer_postcode": "1000", "customer_country": "Bangladesh",
        "value1": plan["name"],
    }
    try:
        res = _sp_pay_request(body)
    except Exception as exc:
        log.warning("shurjoPay session failed: %r", exc)
        _close(tran_id, "failed")
        fail(502, "gateway_unavailable")
    url, sp_order_id = res.get("checkout_url"), res.get("sp_order_id")
    if not url or not sp_order_id:
        log.warning("shurjoPay refused session: %s", res.get("message") or res)
        _close(tran_id, "failed")
        fail(502, "gateway_unavailable")
    # val_id holds the gateway's reference: shurjoPay returns with its own order id, not ours.
    with db.tx() as c:
        c.execute("UPDATE payments SET val_id=? WHERE tran_id=?", (_SP_REF + sp_order_id, tran_id))
    return {"tran_id": tran_id, "gateway_url": url, "amount": plan["amount"], "currency": CURRENCY,
            "sandbox": config.SP_SANDBOX}


@router.get("/status/{tran_id}")
def pay_status(tran_id: str, caller: Caller = Depends(require_user)):
    pay = db.one("SELECT tran_id, plan, amount, currency, status, created_at, paid_at FROM payments "
                 "WHERE tran_id=? AND user_id=?", tran_id, caller.id)
    if pay is None:
        fail(404, "unknown_payment")
    if pay["status"] == "pending":
        ref = db.one("SELECT val_id FROM payments WHERE tran_id=?", tran_id)["val_id"]
        if ref and ref.startswith(_SP_REF):
            # shurjoPay has no server-to-server notice: if the browser never came back, ask shurjoPay now.
            settle_sp(ref[len(_SP_REF):])
            pay = db.one("SELECT tran_id, plan, amount, currency, status, created_at, paid_at FROM payments "
                         "WHERE tran_id=?", tran_id)
    return {"payment": dict(pay), "entitlement": entitlements.status(caller.id, caller.device_id)}


async def _form(request: Request) -> dict:
    try:
        return dict(await request.form())
    except Exception:
        return {}


@router.post("/success", response_class=HTMLResponse)
async def success(request: Request):
    f = await _form(request)
    tran_id, val_id = f.get("tran_id", ""), f.get("val_id", "")
    result = settle(tran_id, val_id) if tran_id and val_id else "unknown"
    return _back_to_app("success" if result == "paid" else "pending" if result == "pending" else "failed", tran_id)


@router.post("/fail", response_class=HTMLResponse)
async def failed(request: Request):
    tran_id = (await _form(request)).get("tran_id", "")
    _close(tran_id, "failed")
    return _back_to_app("failed", tran_id)


@router.post("/cancel", response_class=HTMLResponse)
async def cancelled(request: Request):
    tran_id = (await _form(request)).get("tran_id", "")
    _close(tran_id, "cancelled")
    return _back_to_app("cancelled", tran_id)


@router.post("/ipn")
async def ipn(request: Request):
    f = await _form(request)
    tran_id, val_id = f.get("tran_id", ""), f.get("val_id", "")
    if f.get("status") in ("FAILED", "CANCELLED") and tran_id:
        _close(tran_id, f["status"].lower())
        return {"status": f["status"].lower()}
    if not tran_id or not val_id:
        return {"status": "ignored"}
    return {"status": settle(tran_id, val_id)}


@router.get("/sp/return", response_class=HTMLResponse)
def sp_return(order_id: str = ""):
    status, tran_id = settle_sp(order_id)
    return _back_to_app({"paid": "success", "pending": "pending", "cancelled": "cancelled"}.get(status, "failed"),
                        tran_id)


@router.get("/sp/cancel", response_class=HTMLResponse)
def sp_cancel(order_id: str = ""):
    # Still asked of shurjoPay: a "cancel" link must not undo a payment that actually went through.
    status, tran_id = settle_sp(order_id)
    if status == "pending":
        _close(tran_id, "cancelled")
        status = "cancelled"
    return _back_to_app({"paid": "success", "cancelled": "cancelled"}.get(status, "failed"), tran_id)


_TEXT = {
    "success": ("Payment received", "পেমেন্ট সম্পন্ন হয়েছে"),
    "pending": ("Payment is being confirmed", "পেমেন্ট যাচাই করা হচ্ছে"),
    "failed": ("Payment didn't go through. You weren't charged.", "পেমেন্ট হয়নি। আপনার টাকা কাটা হয়নি।"),
    "cancelled": ("Payment cancelled", "পেমেন্ট বাতিল করা হয়েছে"),
}


def _back_to_app(status: str, tran_id: str) -> HTMLResponse:
    """Sends the browser tab back to the app. Browsers may block an automatic jump, so there's a big button too."""
    url = html.escape(f"{config.APP_RETURN_URL}?{urlencode({'status': status, 'tran_id': tran_id})}", quote=True)
    en, bn = _TEXT[status]
    return HTMLResponse(f"""<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Jachai</title>
<style>body{{font-family:system-ui,sans-serif;text-align:center;padding:48px 20px;font-size:20px;color:#111}}
a{{display:inline-block;margin-top:28px;padding:18px 32px;border-radius:14px;background:#2d4fd8;color:#fff;
text-decoration:none;font-weight:700;font-size:22px}}</style></head><body>
<h1 style="font-size:26px">{en}</h1><p>{bn}</p>
<a href="{url}">Return to Jachai · অ্যাপে ফিরুন</a>
<script>setTimeout(function(){{location.href="{url}"}},300)</script></body></html>""")
