"""Accounts: sign up with a phone number or an email, sign in with a one-time code, bearer-token sessions.

Errors are HTTPException(status, detail={"code": ..., ...}) so the app can show its own translated message.
"""
import hashlib
import hmac
import math
import re
import secrets
import sqlite3
import threading
import time
import unicodedata
from collections import defaultdict, deque
from dataclasses import dataclass
from typing import Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from pydantic import BaseModel, Field

from . import config, db, notify

router = APIRouter(prefix="/auth", tags=["auth"])

_DEV_SECRET = secrets.token_bytes(32)  # used only when OTP_SECRET is unset (development)
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[A-Za-z]{2,}$")


def fail(status: int, code: str, **extra):
    raise HTTPException(status, detail={"code": code, **extra})


# ---------------------------------------------------------------- input normalisation

def ascii_digits(raw: str) -> str:
    """Bangla (০-৯), Arabic-Indic and other decimal digits become 0-9; everything else is kept as is."""
    return "".join(str(unicodedata.decimal(ch)) if unicodedata.decimal(ch, None) is not None else ch
                   for ch in raw or "")


def normalize_phone(raw: str, default_cc: str = "880") -> Optional[str]:
    """E.164 (+8801712345678) or None. Bangladeshi local formats (01712345678) get +880. Bangla digits are fine."""
    s = re.sub(r"[\s\-().]", "", ascii_digits(raw))
    if s.startswith("00"):
        s = "+" + s[2:]
    if not s.startswith("+"):
        if not s.isdigit():
            return None
        if default_cc == "880" and re.fullmatch(r"01\d{9}", s):
            s = "+880" + s[1:]
        elif default_cc == "880" and re.fullmatch(r"1\d{9}", s):
            s = "+880" + s
        else:
            s = "+" + default_cc + s.lstrip("0")
    digits = s[1:]
    if not digits.isdigit() or not 8 <= len(digits) <= 15:
        return None
    if digits.startswith("880") and not re.fullmatch(r"8801[3-9]\d{8}", digits):
        return None  # Bangladeshi mobiles are 01[3-9]XXXXXXXX
    return s


def normalize_email(raw: str) -> Optional[str]:
    s = (raw or "").strip().lower()
    return s if len(s) <= 254 and EMAIL_RE.match(s) else None


# ---------------------------------------------------------------- codes

def _hash_code(target: str, purpose: str, code: str) -> str:
    key = config.OTP_SECRET.encode() if config.OTP_SECRET else _DEV_SECRET
    return hmac.new(key, f"{target}|{purpose}|{code}".encode(), hashlib.sha256).hexdigest()


def can_send(channel: str) -> bool:
    available = notify.sms_available() if channel == "sms" else notify.email_available()
    return available or config.OTP_DEV_ECHO


_ip_hits: dict[str, deque] = defaultdict(deque)
_ip_lock = threading.Lock()
IP_LIMIT_PER_HOUR = 30


def _limit_ip(request: Request):
    ip = request.client.host if request.client else "?"
    now = time.time()
    with _ip_lock:
        hits = _ip_hits[ip]
        while hits and hits[0] < now - 3600:
            hits.popleft()
        if len(hits) >= IP_LIMIT_PER_HOUR:
            fail(429, "rate_limited", retry_after=max(1, math.ceil(hits[0] + 3600 - now)))
        hits.append(now)


def issue_code(target: str, channel: str, purpose: str) -> dict:
    """Creates, stores and sends a code. Enforces the resend cooldown and hourly cap per target."""
    now = db.now()
    with db.tx() as c:
        last = c.execute("SELECT created_at FROM otp_codes WHERE target=? AND purpose=? ORDER BY created_at DESC LIMIT 1",
                         (target, purpose)).fetchone()
        if last and now - last["created_at"] < config.OTP_RESEND_S:
            fail(429, "resend_wait", retry_after=max(1, math.ceil(config.OTP_RESEND_S - (now - last["created_at"]))))
        recent = c.execute("SELECT COUNT(*) FROM otp_codes WHERE target=? AND created_at>?",
                           (target, now - 3600)).fetchone()[0]
        if recent >= config.OTP_MAX_PER_HOUR:
            fail(429, "rate_limited", retry_after=3600)
        code = f"{secrets.randbelow(1_000_000):06d}"
        # A new code replaces any older one for the same purpose.
        c.execute("UPDATE otp_codes SET consumed_at=? WHERE target=? AND purpose=? AND consumed_at IS NULL",
                  (now, target, purpose))
        c.execute("INSERT INTO otp_codes(target, channel, purpose, code_hash, created_at, expires_at) VALUES (?,?,?,?,?,?)",
                  (target, channel, purpose, _hash_code(target, purpose, code), now, now + config.OTP_TTL_S))
    try:
        notify.deliver_code(channel, target, code)
    except notify.DeliveryError:
        # Let the user ask again straight away: the code never arrived.
        with db.tx() as c:
            c.execute("DELETE FROM otp_codes WHERE target=? AND purpose=? AND created_at=?", (target, purpose, now))
        fail(502, "delivery_failed", channel=channel)
    out = {"channel": channel,
           "sent_to": notify.mask_phone(target) if channel == "sms" else notify.mask_email(target)}
    if config.OTP_DEV_ECHO:
        out["dev_code"] = code
    return out


def pending_code(targets: list[str], purpose: str) -> Optional[dict]:
    marks = ",".join("?" * len(targets))
    row = db.one(f"SELECT * FROM otp_codes WHERE target IN ({marks}) AND purpose=? AND consumed_at IS NULL "
                 f"ORDER BY created_at DESC LIMIT 1", *targets, purpose)
    return dict(row) if row else None


def check_code(targets: list[str], purpose: str, code: str, field: str = "code", consume: bool = True) -> dict:
    """Verifies (and by default consumes) the newest open code for any of targets. Raises a coded 400/429 otherwise.

    consume=False lets a caller check several codes first and use them up together with consume_codes(), so a typo
    in one code doesn't burn the other one.
    """
    row = pending_code(targets, purpose)
    if row is None:
        fail(400, "code_expired", field=field)
    now = db.now()
    if row["expires_at"] < now:
        fail(400, "code_expired", field=field)
    if row["attempts"] >= config.OTP_MAX_ATTEMPTS:
        fail(429, "too_many_attempts", field=field)
    if not hmac.compare_digest(row["code_hash"], _hash_code(row["target"], purpose, ascii_digits(code).strip())):
        with db.tx() as c:
            c.execute("UPDATE otp_codes SET attempts=attempts+1 WHERE id=?", (row["id"],))
        left = config.OTP_MAX_ATTEMPTS - row["attempts"] - 1
        if left <= 0:
            fail(429, "too_many_attempts", field=field)
        fail(400, "code_wrong", field=field, attempts_left=left)
    if consume:
        consume_codes(row)
    return row


def consume_codes(*rows: dict) -> None:
    now = db.now()
    with db.tx() as c:
        for row in rows:
            c.execute("UPDATE otp_codes SET consumed_at=? WHERE id=?", (now, row["id"]))


# ---------------------------------------------------------------- sessions

@dataclass
class Caller:
    user: dict
    device_id: Optional[str]
    token_hash: str

    @property
    def id(self) -> int:
        return self.user["id"]


def _token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def create_session(user_id: int, device_id: Optional[str]) -> str:
    token = secrets.token_urlsafe(32)
    now = db.now()
    with db.tx() as c:
        c.execute("INSERT INTO sessions(token_hash, user_id, device_id, created_at, last_seen) VALUES (?,?,?,?,?)",
                  (_token_hash(token), user_id, device_id, now, now))
    return token


def clean_device(device_id: Optional[str]) -> Optional[str]:
    d = (device_id or "").strip()
    return d[:64] if d else None


def optional_user(authorization: Optional[str] = Header(None),
                  x_jachai_device: Optional[str] = Header(None)) -> Optional[Caller]:
    if not authorization or not authorization.lower().startswith("bearer "):
        return None
    th = _token_hash(authorization[7:].strip())
    row = db.one("SELECT s.last_seen, s.revoked, u.* FROM sessions s JOIN users u ON u.id = s.user_id "
                 "WHERE s.token_hash=?", th)
    now = db.now()
    if row is None or row["revoked"] or row["deleted_at"] or now - row["last_seen"] > config.SESSION_DAYS * 86400:
        fail(401, "session_expired")
    if now - row["last_seen"] > 3600:  # sliding expiry, written at most hourly
        with db.tx() as c:
            c.execute("UPDATE sessions SET last_seen=? WHERE token_hash=?", (now, th))
    user = {k: row[k] for k in row.keys() if k not in ("last_seen", "revoked")}
    return Caller(user=user, device_id=clean_device(x_jachai_device), token_hash=th)


def require_user(caller: Optional[Caller] = Depends(optional_user)) -> Caller:
    if caller is None:
        fail(401, "login_required")
    return caller


def public_user(u: dict) -> dict:
    return {"id": u["id"], "name": u["name"], "phone": u["phone"], "email": u["email"],
            "phone_verified": bool(u["phone_verified"]), "email_verified": bool(u["email_verified"]),
            "plan_chosen": u["plan_chosen"], "created_at": u["created_at"]}


def contacts(user) -> list[str]:
    """The phone and/or email an account has (an account may have only one)."""
    return [v for v in (user["phone"], user["email"]) if v]


def user_channel(user, wants: str) -> Optional[str]:
    """Where to send this account a code: the channel asked for if the account has it and it can be sent,
    otherwise the other one. None if neither works."""
    order = [wants, "email" if wants == "sms" else "sms"]
    for ch in order:
        if user["phone" if ch == "sms" else "email"] and can_send(ch):
            return ch
    return None


def find_user(identifier: str) -> Optional[dict]:
    email = normalize_email(identifier) if "@" in (identifier or "") else None
    phone = None if email else normalize_phone(identifier)
    if not email and not phone:
        return None
    row = db.one("SELECT * FROM users WHERE deleted_at IS NULL AND " + ("email=?" if email else "phone=?"),
                 email or phone)
    return dict(row) if row else None


# ---------------------------------------------------------------- endpoints

class SignupStart(BaseModel):
    name: str = Field(max_length=80)
    phone: str = Field("", max_length=32, description="Sign up with a phone number or an email (or both)")
    email: str = Field("", max_length=254)
    country: str = Field("880", max_length=4, description="Default calling code for local numbers")


class SignupVerify(BaseModel):
    name: str = Field(max_length=80)
    phone: str = Field("", max_length=32)
    email: str = Field("", max_length=254)
    country: str = Field("880", max_length=4)
    sms_code: Optional[str] = Field(None, max_length=10)
    email_code: Optional[str] = Field(None, max_length=10)


def _signup_fields(name: Optional[str], phone_raw: str, email_raw: str, country: str):
    """Returns (phone, email); either may be None, but not both. A field that was filled in must be valid."""
    if name is not None and not name.strip():
        fail(400, "invalid_name", field="name")
    phone_raw, email_raw = (phone_raw or "").strip(), (email_raw or "").strip()
    if not phone_raw and not email_raw:
        fail(400, "missing_contact", field="phone")
    phone = normalize_phone(phone_raw, country.lstrip("+") or "880") if phone_raw else None
    if phone_raw and not phone:
        fail(400, "invalid_phone", field="phone")
    email = normalize_email(email_raw) if email_raw else None
    if email_raw and not email:
        fail(400, "invalid_email", field="email")
    return phone, email


@router.post("/signup/start")
def signup_start(body: SignupStart, request: Request):
    phone, email = _signup_fields(body.name, body.phone, body.email, body.country)
    for field, value in (("phone", phone), ("email", email)):
        if value and db.one(f"SELECT 1 FROM users WHERE deleted_at IS NULL AND {field}=?", value):
            fail(409, "account_exists", field=field)
    # Email sign-up needs email delivery; phone-only sign-up needs SMS. Both given: email is required, SMS optional.
    if email and not can_send("email"):
        fail(503, "signup_unavailable")
    if not email and not can_send("sms"):
        fail(503, "channel_unavailable", channel="sms", field="phone")
    _limit_ip(request)
    sent = {}
    if email:
        sent["email"] = issue_code(email, "email", "signup")
    if phone and can_send("sms"):
        sent["sms"] = issue_code(phone, "sms", "signup")
    return {"phone": phone, "email": email, "channels": sorted(sent), "sent": sent,
            "expires_in": config.OTP_TTL_S, "resend_after": config.OTP_RESEND_S}


@router.post("/signup/resend")
def signup_resend(body: SignupStart, request: Request, channel: str = "email"):
    phone, email = _signup_fields(body.name, body.phone, body.email, body.country)
    target = phone if channel == "sms" else email if channel == "email" else None
    if not target or not can_send(channel):
        fail(400, "channel_unavailable", channel=channel)
    _limit_ip(request)
    sent = issue_code(target, channel, "signup")
    return {"sent": {channel: sent}, "expires_in": config.OTP_TTL_S, "resend_after": config.OTP_RESEND_S}


@router.post("/signup/verify")
def signup_verify(body: SignupVerify, x_jachai_device: Optional[str] = Header(None)):
    phone, email = _signup_fields(body.name, body.phone, body.email, body.country)
    # Check every code before using any up: a typo in one must not burn a correct other one.
    rows = []
    if email:
        rows.append(check_code([email], "signup", body.email_code or "", field="email_code", consume=False))
    phone_verified = False
    # Phone-only sign-up always needs the SMS code; with an email too, only if one was sent.
    if phone and (not email or pending_code([phone], "signup")):
        rows.append(check_code([phone], "signup", body.sms_code or "", field="sms_code", consume=False))
        phone_verified = True
    consume_codes(*rows)
    display = body.name.strip()[:80]
    try:
        with db.tx() as c:
            cur = c.execute("INSERT INTO users(name, phone, email, phone_verified, email_verified, created_at) "
                            "VALUES (?,?,?,?,?,?)",
                            (display, phone, email, int(phone_verified), int(bool(email)), db.now()))
            user_id = cur.lastrowid
    except sqlite3.IntegrityError:
        fail(409, "account_exists", field="email" if email else "phone")
    token = create_session(user_id, clean_device(x_jachai_device))
    user = dict(db.one("SELECT * FROM users WHERE id=?", user_id))
    return {"token": token, "user": public_user(user)}


class LoginStart(BaseModel):
    identifier: str = Field(max_length=254)
    channel: Optional[str] = Field(None, description="sms or email; default: the identifier's own channel")


class LoginVerify(BaseModel):
    identifier: str = Field(max_length=254)
    code: str = Field(max_length=10)


@router.post("/login/start")
def login_start(body: LoginStart, request: Request):
    user = find_user(body.identifier)
    if user is None:
        fail(404, "no_account")
    wants = body.channel or ("email" if "@" in body.identifier else "sms")
    if wants not in ("sms", "email"):
        fail(400, "channel_unavailable", channel=wants)
    channel = user_channel(user, wants)
    if channel is None:
        fail(503, "signup_unavailable")
    _limit_ip(request)
    sent = issue_code(user["phone"] if channel == "sms" else user["email"], channel, "login")
    return {**sent, "expires_in": config.OTP_TTL_S, "resend_after": config.OTP_RESEND_S}


@router.post("/login/verify")
def login_verify(body: LoginVerify, x_jachai_device: Optional[str] = Header(None)):
    user = find_user(body.identifier)
    if user is None:
        fail(404, "no_account")
    row = check_code(contacts(user), "login", body.code)
    if row["channel"] == "sms" and not user["phone_verified"]:
        with db.tx() as c:
            c.execute("UPDATE users SET phone_verified=1 WHERE id=?", (user["id"],))
        user["phone_verified"] = 1
    token = create_session(user["id"], clean_device(x_jachai_device))
    return {"token": token, "user": public_user(user)}


@router.post("/logout")
def logout(caller: Caller = Depends(require_user)):
    with db.tx() as c:
        c.execute("UPDATE sessions SET revoked=1 WHERE token_hash=?", (caller.token_hash,))
    return {"status": "ok"}
