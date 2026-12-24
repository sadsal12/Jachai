"""All tunables come from environment variables so the demo can be re-tuned without a redeploy of code."""
import os
from pathlib import Path


def _bool(name: str, default: bool) -> bool:
    return os.getenv(name, str(default)).strip().lower() in {"1", "true", "yes", "on"}


DATA_DIR = Path(__file__).resolve().parent.parent / "data"

# Day 1 behaviour: fixed job id, alternating red/green, zero inference.
MOCK_MODE = _bool("MOCK_MODE", False)

# Visual pipeline
ENABLE_ML = _bool("ENABLE_ML", True)
# Chosen with scripts/compare_models.py on samples/: 9/9 correct (fakes 1.00, real photos ≤ 0.50).
# The previous default (prithivMLmods/Deep-Fake-Detector-v2-Model) scored real photos as fake.
MODEL_ID = os.getenv("MODEL_ID", "Ateeqq/ai-vs-human-image-detector")
FAKE_LABEL = os.getenv("FAKE_LABEL", "")  # force which model label means "fake" if auto-detection guesses wrong
FAKE_THRESHOLD = float(os.getenv("FAKE_THRESHOLD", "0.75"))
VIDEO_FRAMES = int(os.getenv("VIDEO_FRAMES", "6"))

# Text / claim pipeline
OCR_LANGS = os.getenv("OCR_LANGS", "ben+eng")
OCR_TIMEOUT_S = float(os.getenv("OCR_TIMEOUT_S", "5"))
TESSERACT_CMD = os.getenv("TESSERACT_CMD", "")
# Tuned on tests/test_matcher_calibration.py: hoax paraphrases score ≥ 0.63, unrelated news ≤ 0.47.
HOAX_THRESHOLD = float(os.getenv("HOAX_THRESHOLD", "0.58"))
ENABLE_EMBEDDINGS = _bool("ENABLE_EMBEDDINGS", False)
EMBED_MODEL_ID = os.getenv("EMBED_MODEL_ID", "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2")

# Job handling
JOB_TIMEOUT_S = float(os.getenv("JOB_TIMEOUT_S", "8"))
JOB_TTL_S = int(os.getenv("JOB_TTL_S", "900"))
MAX_UPLOAD_MB = int(os.getenv("MAX_UPLOAD_MB", "50"))

# ---------------------------------------------------------------- production / accounts
# "production" refuses unsafe flags at startup (see check_startup()).
APP_ENV = os.getenv("APP_ENV", "development").strip().lower()

# SQLite file for accounts, sessions, quota and payments. On Railway mount a volume at /data
# and set DB_PATH=/data/jachai.db, or every redeploy wipes the accounts.
DB_PATH = os.getenv("DB_PATH", str(Path(__file__).resolve().parent.parent / "state" / "jachai.db"))

# /verify/* need a signed-in account. Only switch off for local experiments.
REQUIRE_AUTH = _bool("REQUIRE_AUTH", True)

# Free tier: N checks in any rolling window (a rolling window can't be reset by changing time zone).
FREE_CHECKS = int(os.getenv("FREE_CHECKS", "5"))
FREE_WINDOW_H = int(os.getenv("FREE_WINDOW_H", "24"))
TRIAL_DAYS = int(os.getenv("TRIAL_DAYS", "7"))
IDEMPOTENCY_TTL_S = int(os.getenv("IDEMPOTENCY_TTL_S", "600"))

# Sign-in codes
OTP_SECRET = os.getenv("OTP_SECRET", "")  # HMAC key for stored codes; required in production
OTP_TTL_S = int(os.getenv("OTP_TTL_S", "300"))
OTP_MAX_ATTEMPTS = int(os.getenv("OTP_MAX_ATTEMPTS", "5"))
OTP_RESEND_S = int(os.getenv("OTP_RESEND_S", "60"))
OTP_MAX_PER_HOUR = int(os.getenv("OTP_MAX_PER_HOUR", "6"))
# Sandbox/dev only: also return the code in the API response so the app can show it.
OTP_DEV_ECHO = _bool("OTP_DEV_ECHO", False)
SESSION_DAYS = int(os.getenv("SESSION_DAYS", "90"))

# SMS for sign-in codes. "" = not configured: codes go to email only and the phone stays unverified.
SMS_PROVIDER = os.getenv("SMS_PROVIDER", "").strip().lower()  # bulksmsbd | twilio
SMS_API_KEY = os.getenv("SMS_API_KEY", "")
SMS_SENDER_ID = os.getenv("SMS_SENDER_ID", "")
TWILIO_ACCOUNT_SID = os.getenv("TWILIO_ACCOUNT_SID", "")
TWILIO_AUTH_TOKEN = os.getenv("TWILIO_AUTH_TOKEN", "")
TWILIO_FROM = os.getenv("TWILIO_FROM", "")

# Email for sign-in codes and receipts
SMTP_HOST = os.getenv("SMTP_HOST", "")
SMTP_PORT = int(os.getenv("SMTP_PORT", "587"))
SMTP_USER = os.getenv("SMTP_USER", "")
SMTP_PASS = os.getenv("SMTP_PASS", "")
SMTP_FROM = os.getenv("SMTP_FROM", "")

# SSLCommerz (sandbox by default: test payments, no real money)
SSLCZ_STORE_ID = os.getenv("SSLCZ_STORE_ID", "")
SSLCZ_STORE_PASS = os.getenv("SSLCZ_STORE_PASS", "")
SSLCZ_SANDBOX = _bool("SSLCZ_SANDBOX", True)
PUBLIC_BASE_URL = os.getenv("PUBLIC_BASE_URL", "").rstrip("/")  # where the gateway sends the browser back to us
APP_RETURN_URL = os.getenv("APP_RETURN_URL", "jachai://pay/result")

# Which gateway /pay/init uses: sslcommerz | shurjopay
PAYMENT_PROVIDER = os.getenv("PAYMENT_PROVIDER", "sslcommerz").strip().lower()

# shurjoPay (sandbox by default). The public sandbox login is in shurjoPay's integration guide; live credentials
# and the order prefix come from shurjoPay after onboarding.
SP_USERNAME = os.getenv("SP_USERNAME", "")
SP_PASSWORD = os.getenv("SP_PASSWORD", "")
SP_PREFIX = os.getenv("SP_PREFIX", "")
SP_SANDBOX = _bool("SP_SANDBOX", True)


def payment_sandbox() -> bool:
    """True when the active gateway moves no real money."""
    return SP_SANDBOX if PAYMENT_PROVIDER == "shurjopay" else SSLCZ_SANDBOX

# Misc hardening
DOCS_ADMIN_TOKEN = os.getenv("DOCS_ADMIN_TOKEN", "")
ENABLE_DEMO_OVERRIDES = _bool("ENABLE_DEMO_OVERRIDES", False)
CORS_ORIGINS = [o.strip() for o in os.getenv("CORS_ORIGINS", "https://jachai-demo.pages.dev").split(",") if o.strip()]


def check_startup() -> list[str]:
    """Problems that must stop a production server. Development only logs them."""
    problems = []
    if APP_ENV == "production":
        if PAYMENT_PROVIDER not in ("sslcommerz", "shurjopay"):
            problems.append(f"PAYMENT_PROVIDER must be sslcommerz or shurjopay, not {PAYMENT_PROVIDER!r}")
        if OTP_DEV_ECHO:
            problems.append("OTP_DEV_ECHO must be off in production")
        if not OTP_SECRET:
            problems.append("OTP_SECRET is required in production")
        if not REQUIRE_AUTH:
            problems.append("REQUIRE_AUTH must be on in production")
        if MOCK_MODE:
            problems.append("MOCK_MODE must be off in production")
        if ENABLE_DEMO_OVERRIDES:
            problems.append("ENABLE_DEMO_OVERRIDES must be off in production")
    return problems
