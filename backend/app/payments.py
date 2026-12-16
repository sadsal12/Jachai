"""Premium purchases through SSLCommerz (sandbox by default: test cards, no real money).

Flow: app -> POST /pay/init -> GatewayPageURL opened in a browser tab -> customer pays -> SSLCommerz posts to
/pay/success (browser) and /pay/ipn (server-to-server) -> we confirm with the validation API, check the amount,
extend the subscription once -> the success page sends the browser back to the app (jachai://pay/result).

Nothing from the browser is trusted: a payment counts only after the validation API says VALID/VALIDATED for
our tran_id with the exact plan amount. settle() is idempotent so success + IPN never extend twice.
"""
import html
import logging
import secrets
import time
from typing import Optional
from urllib.parse import urlencode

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
    return bool(config.SSLCZ_STORE_ID and config.SSLCZ_STORE_PASS and config.PUBLIC_BASE_URL)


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


# ---------------------------------------------------------------- core

def settle(tran_id: str, val_id: str) -> str:
    """Validates a payment with SSLCommerz and grants Premium once. Returns the payment's final status."""
    pay = db.one("SELECT * FROM payments WHERE tran_id=?", tran_id)
    if pay is None:
        log.warning("settle: unknown tran_id %s", tran_id)
        return "unknown"
    if pay["status"] == "paid":
        return "paid"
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
    days = PLANS[pay["plan"]]["days"]
    with db.tx() as c:
        # Re-check inside the lock: the browser callback and the IPN can arrive together.
        cur = c.execute("UPDATE payments SET status='paid', val_id=?, paid_at=? WHERE tran_id=? AND status!='paid'",
                        (val_id, db.now(), tran_id))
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
    return {"currency": CURRENCY, "sandbox": config.SSLCZ_SANDBOX, "configured": configured(),
            "plans": [{"id": k, "amount": v["amount"], "days": v["days"]} for k, v in PLANS.items()]}


@router.post("/init")
def init(body: PayInit, caller: Caller = Depends(require_user)):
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
    base = config.PUBLIC_BASE_URL
    form = {
        "store_id": config.SSLCZ_STORE_ID, "store_passwd": config.SSLCZ_STORE_PASS,
        "total_amount": f"{plan['amount']:.2f}", "currency": CURRENCY, "tran_id": tran_id,
        "success_url": f"{base}/pay/success", "fail_url": f"{base}/pay/fail",
        "cancel_url": f"{base}/pay/cancel", "ipn_url": f"{base}/pay/ipn",
        "cus_name": u["name"] or "Jachai user", "cus_email": u["email"], "cus_phone": u["phone"],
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


@router.get("/status/{tran_id}")
def pay_status(tran_id: str, caller: Caller = Depends(require_user)):
    pay = db.one("SELECT tran_id, plan, amount, currency, status, created_at, paid_at FROM payments "
                 "WHERE tran_id=? AND user_id=?", tran_id, caller.id)
    if pay is None:
        fail(404, "unknown_payment")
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
