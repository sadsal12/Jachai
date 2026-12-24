# API Contract (locked Day 1)

Base URL: the deployed HTTPS URL (Railway/Render). Never `localhost` in a build you hand to someone else.

| Endpoint | Method | Body | Returns |
|---|---|---|---|
| `/verify/media` | POST multipart | form field `file` (image/* or video/*) | `202` → `JobCreated` · `402` when the free checks are used up |
| `/verify/text` | POST json | `{"text": "..."}` | `202` → `JobCreated` · `400` for empty / whitespace-only text · `402` as above |
| `/result/{job_id}` | GET | — | `200` → `Result` (poll every 1.5 s until `status != "pending"`) |
| `/health` | GET | — | `200` → engine status |

## JobCreated

```json
{ "job_id": "3f2a…", "status": "pending", "poll_after_ms": 1500 }
```

## Result

```json
{
  "job_id": "3f2a…",
  "status": "done",                 // "pending" | "done" | "error"
  "kind": "image",                  // "image" | "video" | "text"
  "verdict": "red",                 // "red" | "green"  ← the only thing the big screen needs
  "label": "AI_GENERATED",          // AI_GENERATED | LIKELY_AUTHENTIC | KNOWN_HOAX | NO_KNOWN_MATCH
  "confidence": 0.87,               // confidence in the shown verdict, 0–1
  "fake_probability": 0.87,         // raw visual score (null for text)
  "title":       { "en": "Likely fake", "bn": "সম্ভবত ভুয়া" },   // the app shows only its own language
  "explanation": { "en": "Signs of AI or editing found in this photo.", "bn": "এই ছবিতে এআই বা এডিটের লক্ষণ পাওয়া গেছে।" },
  "engine": "model",                // model | heuristic | fallback | hoax_db | override | mock
  "frames_analyzed": null,          // int for video
  "matched_claim": null,            // { id, claim_en, claim_bn, similarity } for KNOWN_HOAX
  "extracted_text": null,           // OCR text when a screenshot went through the claim path
  "elapsed_ms": 1840
}
```

Rules:
- `verdict`, `title`, `explanation` are always present when `status == "done"`.
- The server always answers within `JOB_TIMEOUT_S` (default 8 s): on timeout it returns a heuristic verdict with `engine: "fallback"`, so the client should never need its own verdict logic.
- Unknown / expired `job_id` → `404`. Unsupported file type → `415`. File too large → `413`.
- Fields are only ever **added**, never renamed or removed.

---

# Accounts, plans and payments (added in 0.5.0)

Every request from the app carries two headers:

- `Authorization: Bearer <token>`: from sign-up or log-in. Sessions slide: 90 days from the last use.
- `X-Jachai-Device: <ANDROID_ID>`: used only so the free trial is given once per phone.

`/verify/*` also takes `Idempotency-Key: <uuid>`: a repeat within 10 minutes returns the same `job_id` and
isn't counted again (double taps, retries). With `REQUIRE_AUTH=true` (production) `/verify/*` without a session
returns `401 login_required`.

## Errors

Every error is `{"detail": {"code": "...", ...}}`. The app maps `code` to a sentence; it never shows raw text.

| Code | HTTP | Extra fields | Meaning |
|---|---|---|---|
| `invalid_name` / `invalid_phone` / `invalid_email` | 400 | `field` | Fails validation (phones become E.164; Bangla digits are accepted) |
| `account_exists` | 409 | `field` (`phone` or `email`) | Log in instead |
| `no_account` | 404 | | Log-in identifier not found |
| `channel_unavailable` | 400 | `channel` | Asked for SMS or email when that channel isn't set up |
| `code_wrong` | 400 | `field`, `attempts_left` | |
| `code_expired` | 400 | `field` | Expired, already used, or never sent |
| `too_many_attempts` | 429 | `field` | 5 wrong tries; ask for a new code |
| `resend_wait` / `rate_limited` | 429 | `retry_after` (s) | 60 s between codes, 6 an hour per target, 30 an hour per IP |
| `delivery_failed` | 502 | `channel` | SMS or email provider refused |
| `signup_unavailable` | 503 | | No way to send codes is configured |
| `login_required` / `session_expired` | 401 | | |
| `quota` | 402 | `next_free_at` (epoch s) | Free checks used up |
| `trial_used` / `already_premium` | 409 | | |
| `payments_unavailable` / `gateway_unavailable` | 503 / 502 | | |

## Sign-up and log-in (`/auth`)

| Endpoint | Body | Returns |
|---|---|---|
| `POST /auth/signup/start` | `{name, phone?, email?, country}`: a phone **or** an email (the app sends one); `country` = calling code, e.g. `"880"` | `{phone, email, channels, sent: {email?: CodeSent, sms?: CodeSent}, expires_in, resend_after}`. Only the given contact gets a code. Neither given: `400 missing_contact`. Phone only and no SMS: `503 channel_unavailable`. |
| `POST /auth/signup/resend?channel=sms\|email` | same as start | `{sent: {<channel>: CodeSent}, expires_in, resend_after}` |
| `POST /auth/signup/verify` | `{name, phone?, email?, country, email_code?, sms_code?}` | `{token, user}`. `email_code` for an email sign-up, `sms_code` for a phone one (with both contacts, `sms_code` only if an SMS was sent). All codes are checked before any is used up. The user's `phone` or `email` may be `null`. |
| `POST /auth/login/start` | `{identifier, channel?}` (phone or email; `channel` `sms`/`email`) | `CodeSent + {expires_in, resend_after}`. Falls back to email when SMS isn't set up. |
| `POST /auth/login/verify` | `{identifier, code}` | `{token, user}` |
| `POST /auth/logout` | | `{status: "ok"}` and the session is revoked |

`CodeSent` = `{channel, sent_to}` with `sent_to` masked (`+880•••••••678`, `r•••@example.com`). With
`OTP_DEV_ECHO=true` (sandbox/dev only, refused when `APP_ENV=production`) it also has `dev_code`.

`user` = `{id, name, phone, email, phone_verified, email_verified, plan_chosen, created_at}`.

## Account and plan (`/me`)

| Endpoint | Body | Returns |
|---|---|---|
| `GET /me` | | `{user, entitlement}` |
| `POST /me/plan` | `{plan: "free" \| "trial"}` | `{entitlement}` (the choice made at the end of sign-up) |
| `POST /me/delete/start` | | `CodeSent + {expires_in}` (code to the account's email) |
| `POST /me/delete` | `{code}` | `{status: "deleted"}`: personal data removed, sessions revoked, payments kept without the name |

```json
"entitlement": {
  "tier": "free",              // "free" | "trial" | "premium" | "expired"
  "plan": null,                // "trial" | "monthly" | "yearly" | null
  "expires_at": null,          // epoch seconds, for trial / premium / expired
  "unlimited": false,
  "free_limit": 5,
  "window_hours": 24,          // rolling window, so time zones never matter
  "checks_left": 3,            // null when unlimited
  "next_free_at": 1765900000,  // when the oldest counted check leaves the window; null if checks are left
  "trial_available": false,    // false once this account OR this phone has had a trial
  "sandbox": true,             // payments go to the active gateway's sandbox (no real money)
  "server_time": 1765813600
}
```

## Payments (`/pay`, SSLCommerz or shurjoPay)

`PAYMENT_PROVIDER` picks the gateway. The app doesn't need to know which one: it opens `gateway_url` and then asks
`/pay/status`.

| Endpoint | Body | Returns |
|---|---|---|
| `GET /pay/plans` | | `{currency: "BDT", sandbox, configured, provider, plans: [{id: "monthly", amount: 149, days: 30}, {id: "yearly", amount: 1200, days: 365}]}` |
| `POST /pay/init` | `{plan: "monthly" \| "yearly"}` | `{tran_id, gateway_url, amount, currency, sandbox}`; open `gateway_url` in a browser tab |
| `GET /pay/status/{tran_id}` | | `{payment, entitlement}`; the app trusts this, never the redirect |
| `POST /pay/success`, `/pay/fail`, `/pay/cancel` | SSLCommerz form | HTML page that sends the browser to `jachai://pay/result?status=…&tran_id=…` |
| `POST /pay/ipn` | SSLCommerz form | Server-to-server confirmation |
| `GET /pay/sp/return`, `/pay/sp/cancel` | `?order_id=` (shurjoPay) | Same HTML return page, after asking shurjoPay's verification API |

A payment counts only after the gateway's own API confirms it: the SSLCommerz validator says `VALID`/`VALIDATED`,
or shurjoPay's verification says `sp_code` `1000`, with the same `tran_id`, currency and amount. shurjoPay has no
server-to-server notice, so `/pay/status` asks shurjoPay again while a payment is still pending. Settling is idempotent (a repeated IPN or redirect changes nothing), and renewing early adds the new
days on top of the time left. Premium is prepaid and never renews by itself.

