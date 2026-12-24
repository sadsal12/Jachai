"""What an account may do: free (N checks per rolling window), trial, premium, or expired (back to free limits).

Premium is a prepaid period (SSLCommerz has no recurring billing): subscriptions.expires_at in the future = unlimited.
The free trial is a subscription row with plan "trial", allowed once per account and once per device.
"""
from typing import Optional

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field

from . import auth, config, db
from .auth import Caller, fail, require_user

router = APIRouter(tags=["account"])


def status(user_id: int, device_id: Optional[str] = None) -> dict:
    now = db.now()
    sub = db.one("SELECT plan, expires_at FROM subscriptions WHERE user_id=?", user_id)
    if sub and sub["expires_at"] > now:
        tier = "trial" if sub["plan"] == "trial" else "premium"
    elif sub:
        tier = "expired"
    else:
        tier = "free"
    out = {
        "tier": tier,
        "plan": sub["plan"] if sub else None,
        "expires_at": sub["expires_at"] if sub else None,
        "unlimited": tier in ("trial", "premium"),
        "free_limit": config.FREE_CHECKS,
        "window_hours": config.FREE_WINDOW_H,
        "checks_left": None,
        "next_free_at": None,
        "trial_available": trial_available(user_id, device_id),
        "sandbox": config.payment_sandbox(),
        "server_time": now,
    }
    if not out["unlimited"]:
        used = db.all_rows("SELECT created_at FROM checks WHERE user_id=? AND created_at>? ORDER BY created_at",
                           user_id, now - config.FREE_WINDOW_H * 3600)
        out["checks_left"] = max(0, config.FREE_CHECKS - len(used))
        if used and out["checks_left"] == 0:
            # The slot that frees up first is the oldest check still inside the window.
            out["next_free_at"] = used[len(used) - config.FREE_CHECKS]["created_at"] + config.FREE_WINDOW_H * 3600
    return out


def trial_available(user_id: int, device_id: Optional[str]) -> bool:
    if db.one("SELECT 1 FROM trials WHERE user_id=?", user_id):
        return False
    if device_id and db.one("SELECT 1 FROM trials WHERE device_id=?", device_id):
        return False
    return True


def start_trial(caller: Caller):
    with db.tx() as c:
        if not trial_available(caller.id, caller.device_id):
            fail(409, "trial_used")
        now = db.now()
        sub = c.execute("SELECT expires_at FROM subscriptions WHERE user_id=?", (caller.id,)).fetchone()
        if sub and sub["expires_at"] > now:
            fail(409, "already_premium")
        c.execute("INSERT INTO trials(user_id, device_id, started_at) VALUES (?,?,?)", (caller.id, caller.device_id, now))
        c.execute("INSERT INTO subscriptions(user_id, plan, expires_at) VALUES (?,?,?) "
                  "ON CONFLICT(user_id) DO UPDATE SET plan=excluded.plan, expires_at=excluded.expires_at",
                  (caller.id, "trial", now + config.TRIAL_DAYS * 86400))


def charge_check(user_id: int, idempotency_key: Optional[str], create_job) -> str:
    """Counts one check against the quota and creates the job, atomically.

    A repeated Idempotency-Key (a double tap, a retry after a dropped connection) returns the first job and
    charges nothing. Over the free limit raises 402 with next_free_at.
    """
    key = (idempotency_key or "").strip()[:80] or None
    now = db.now()
    with db.tx() as c:
        c.execute("DELETE FROM idempotency WHERE created_at<?", (now - config.IDEMPOTENCY_TTL_S,))
        if key:
            hit = c.execute("SELECT job_id FROM idempotency WHERE user_id=? AND key=?", (user_id, key)).fetchone()
            if hit:
                return hit["job_id"]
        st = status(user_id)
        if not st["unlimited"] and st["checks_left"] <= 0:
            fail(402, "quota", next_free_at=st["next_free_at"], free_limit=config.FREE_CHECKS,
                 window_hours=config.FREE_WINDOW_H, tier=st["tier"])
        job_id = create_job()
        c.execute("INSERT INTO checks(user_id, created_at) VALUES (?,?)", (user_id, now))
        if key:
            c.execute("INSERT INTO idempotency(user_id, key, job_id, created_at) VALUES (?,?,?,?)",
                      (user_id, key, job_id, now))
    return job_id


# ---------------------------------------------------------------- endpoints

@router.get("/me")
def me(caller: Caller = Depends(require_user)):
    return {"user": auth.public_user(caller.user), "entitlement": status(caller.id, caller.device_id)}


class PlanChoice(BaseModel):
    plan: str = Field(description="free or trial; paid plans go through /pay/init")


@router.post("/me/plan")
def choose_plan(body: PlanChoice, caller: Caller = Depends(require_user)):
    if body.plan not in ("free", "trial"):
        fail(400, "invalid_plan")
    if body.plan == "trial":
        start_trial(caller)
    with db.tx() as c:
        c.execute("UPDATE users SET plan_chosen=? WHERE id=?", (body.plan, caller.id))
    return {"entitlement": status(caller.id, caller.device_id)}


@router.post("/me/delete/start")
def delete_start(caller: Caller = Depends(require_user)):
    """Sends a confirmation code before an account is deleted (to email when the account has one)."""
    u = caller.user
    channel = auth.user_channel(u, "email")
    if channel is None:
        auth.fail(503, "signup_unavailable")
    return {**auth.issue_code(u["email"] if channel == "email" else u["phone"], channel, "delete"),
            "expires_in": config.OTP_TTL_S}


class DeleteConfirm(BaseModel):
    code: str = Field(max_length=10)


@router.post("/me/delete")
def delete_account(body: DeleteConfirm, caller: Caller = Depends(require_user)):
    u = caller.user
    auth.check_code(auth.contacts(u), "delete", body.code)
    with db.tx() as c:
        uid = caller.id
        c.execute("UPDATE users SET name=NULL, phone=NULL, email=NULL, deleted_at=? WHERE id=?", (db.now(), uid))
        c.execute("DELETE FROM sessions WHERE user_id=?", (uid,))
        c.execute("DELETE FROM checks WHERE user_id=?", (uid,))
        c.execute("DELETE FROM idempotency WHERE user_id=?", (uid,))
        c.execute("DELETE FROM subscriptions WHERE user_id=?", (uid,))
        c.execute("DELETE FROM otp_codes WHERE target IN (?,?)", (u["email"], u["phone"]))
        # Payment records are kept for accounting but no longer point at the person.
        c.execute("UPDATE payments SET user_id=NULL WHERE user_id=?", (uid,))
        # The device keeps its trial mark so deleting and re-creating an account can't restart the trial.
        c.execute("UPDATE trials SET user_id=NULL WHERE user_id=?", (uid,))
    return {"status": "deleted"}
