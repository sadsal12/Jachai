# Jachai: from approved demo to production-ready (Remaining plan.png)

## Context
The app was okayed. The 3 Dec 2026 meeting notes (`Remaining plan.png`) list 9 areas to finish before the next meeting: paywall, business logic, edge cases, no demo-level features, analytics, accessibility, ease and wow factor, target group, and a smaller bubble.

**What the app has today**
- Android: Java, about 16 files. No accounts, no billing, no database (counters in SharedPreferences, 5 recent checks, a 14-day day-count string). No onboarding, no monthly view, no protection against double taps.
- Settings: the Notifications switch and the Privacy row do nothing. The developer "Server URL" field is visible to every user. Profile is a static "Guest / Accounts are coming soon" page.
- Backend: FastAPI. No users, no auth on the verify endpoints, no limits, no persistent storage (the job store is in memory).

**Decisions you made**
- **Accounts.** Sign up with phone number and email, verified by OTP. Choose a plan while creating the account.
- **Payment.** A dummy payment through the **SSLCommerz sandbox**. No real money moves.
- **Free tier.** 5 checks in any rolling 24 hours.
- **Premium.** Unlimited checks, the floating bubble, full history and monthly/all-time insights. Starts with a 7-day free trial.
- **Target group.** Bangladesh first, then the diaspora:
  - users are Bangladeshi adults aged 50 and over;
  - buyers are their adult children in Bangladesh or abroad (UK, Middle East, US, Malaysia).
- **Notifications.** A weekly safety summary, trial/subscription reminders, and the bubble's running indicator.

**Process:** AGENTS.md requires a `PLAN.md` artifact. Once you approve this plan, step 0 copies it to `PLAN.md` in the repo.

---

## Phase A: Backend (`backend/`)

**A1. Persistent storage**
- New `app/db.py` on stdlib `sqlite3`, stored at `DATA_DIR/jachai.db`. On Railway that is a volume mounted at `/data`.
- Tables:
  - `users(id, name, phone_e164 UNIQUE, email UNIQUE, phone_verified, email_verified, created_at, deleted_at)`
  - `otp_codes(id, target, channel sms|email, purpose signup|login, code_hash, expires_at, attempts, created_at)`
  - `sessions(token_hash PK, user_id, device_id, created_at, last_seen, revoked)`
  - `trials(user_id, device_id, started_at)`: one trial per account and per device, so new accounts on one phone can't farm trials.
  - `checks(id, user_id, created_at)`: used for the quota.
  - `payments(tran_id PK, user_id, plan, amount, status, val_id, created_at, paid_at)`
  - `subscriptions(user_id PK, plan, expires_at, last_tran_id)`

**A2. Auth with phone, email and OTP** (new `app/auth.py`)
- Signup
  - `POST /auth/signup/start {name, phone, email}` checks the input:
    - the phone is normalised to E.164 (default +880, other countries allowed for diaspora users);
    - the email is checked for format;
    - if the phone or email is already registered, it returns 409 with "Log in instead".
  - It then sends one 6-digit code by SMS and one by email.
  - `POST /auth/signup/verify {phone, email, sms_code, email_code}` creates the user once both codes match. It returns a session token.
- Login
  - `POST /auth/login/start {identifier}` takes a phone or email and sends one code to it.
  - `POST /auth/login/verify` checks the code and returns a session token.
- Code rules: hashed with HMAC, valid 5 minutes, at most 5 wrong attempts, 60 s cooldown between resends, rate-limited per target and per IP.
- Other endpoints:
  - `POST /auth/logout` revokes the session.
  - `DELETE /me`: account deletion. Google Play requires this in the app whenever accounts can be created. It removes personal data and anonymises payment rows.
  - `GET /me` returns the profile plus the entitlement.
- Delivery goes through a pluggable `app/notify.py`:
  - SMS via an `SmsSender` interface; first adapter: SSL Wireless or BulkSMSBD.
  - Email via SMTP.
  - **`OTP_DEV_ECHO=true`** (sandbox/dev only): the code also comes back in the API response, so the demo works without paying for SMS. Production refuses to start with this flag on.
- Session tokens: random 32-byte, stored as a hash, sliding 90-day lifetime. The app sends `Authorization: Bearer` with every request, plus `X-Jachai-Device` (ANDROID_ID, used for trial abuse checks).

**A3. Entitlements and quota** (new `app/entitlements.py`)
- `GET /me` returns the entitlement as `{tier: free|trial|premium|expired, expires_at, checks_left, next_free_at, trial_available, sandbox}`.
- `POST /me/plan {plan: free|trial}` saves the free or trial choice made at signup. The paid plans go through A4.
- `/verify/text` and `/verify/media`:
  - require auth;
  - free and expired users get 5 checks in a rolling 24 hours, then **402** `{reason: "quota", next_free_at}`. The rolling window doesn't depend on time zones.
  - a check is charged only after the job is accepted; 400/413/415 are free.
- `Idempotency-Key` header: a repeat within 10 minutes returns the same job and charges nothing (backend half of the double-tap fix).
- The web demo and the MCP servers keep a separate route with a per-IP limit.

**A4. SSLCommerz sandbox** (new `app/payments.py`)
- Env: `SSLCZ_STORE_ID`, `SSLCZ_STORE_PASS`, `SSLCZ_SANDBOX=true`, `PUBLIC_BASE_URL`.
- Plans:
  - Premium monthly: ৳149 for 30 days
  - Premium yearly: ৳1,200 for 365 days
- `POST /pay/init {plan}` (auth) fills in the customer's name, phone and email from the account and returns `GatewayPageURL`.
- `/pay/success`, `/pay/fail`, `/pay/cancel` and `/pay/ipn`:
  - each calls the validator API and requires status VALID or VALIDATED and an amount equal to the plan price;
  - processing is idempotent, so a duplicate IPN doesn't extend the subscription twice;
  - renewing before expiry adds the new period on top of the old one;
  - they finish by redirecting to `jachai://pay/result?status=…`.
- No recurring charge: Premium is a prepaid period, and expiry drops the account back to free.
- **Restoring a purchase is just logging in** on the new phone. The subscription belongs to the account, not the device.

**A5. Production hygiene**
- Docs-portal admin token goes to env `DOCS_ADMIN_TOKEN` (`docs_portal.py:55`, and where it's printed at about line 1487).
- Demo overrides only load with `ENABLE_DEMO_OVERRIDES=true`.
- Narrow the CORS origins.

**A6. Tests** (`test_auth.py`, `test_entitlements.py`, `test_payments.py`)
- OTP: happy path, wrong code, expired code, too many attempts, resend cooldown, duplicate phone or email.
- Login by phone and by email; logout; delete account.
- Rolling quota and the 402 response; idempotent replay; trial once per account and per device.
- Payments with the gateway mocked:
  - success, fail and cancel;
  - a tampered amount is rejected;
  - a duplicate IPN is ignored.
- Expiry.
- The 30 existing tests are updated with an auth fixture and stay green; this is the AGENTS.md gate.

## Phase B: Android account flow (new)

**B1. Auth screens** (`auth/` package)
- `WelcomeActivity`: "Create account" and "I already have an account".
- `SignupActivity`: name, phone (country picker, default 🇧🇩 +880), email.
  - Checks happen as the user types, with large fields and plain-language errors.
- `OtpActivity`:
  - Large 6-digit input that reads the SMS automatically through the SMS Retriever API.
  - Resend countdown, and "Didn't get it? Send to email instead".
  - Dev mode shows "Test code: 123456".
- `LoginActivity`: one field that accepts a phone or an email, then the OTP screen.

**B2. Choose a plan during signup** (`PlanChoiceActivity`, the last step of signup)
- Three large cards:
  - **Free**: 5 checks a day;
  - **Try Premium free for 7 days** (recommended);
  - **Premium**: ৳149/month or ৳1,200/year, paid through SSLCommerz.
- Paying opens the Phase D checkout. If the payment fails or is cancelled, the user can pick Free or the trial instead, so they're never stuck.

**B3. Session handling**
- New `auth/SessionStore` keeps the token in `EncryptedSharedPreferences` (`androidx.security:security-crypto`).
- An OkHttp interceptor adds the Bearer token and `X-Jachai-Device`.
- A 401 clears the session and goes to Welcome, and any unsent text is kept.
- The startup route: not onboarded → onboarding (G1) → Welcome/Signup → plan choice → Main.

**B4. Real Profile**
- Replaces "Guest": name, phone and email (masked), plan card (tier, expiry, checks left, Upgrade/Renew).
- Log out.
- Delete account, with a confirmation step and a re-enter-OTP step.

## Phase C: Android data layer (business logic, persistence)

**C1. Room database**
- Add `androidx.room` and `androidx.work`.
- `data/CheckEntity` columns: id, userId, createdAt, zoneId, kind, verdict, label, confidence, title and explanation in Bangla and English, engine, a text snippet, jobId.
- Export the schema, and write an explicit `Migration` for every version bump, so updates keep data.

**C2. Move existing data out of `UiPrefs`**
- One-time import of the existing `recent` list and counters from `UiPrefs.java`. The counters become a legacy baseline row, so all-time totals still add up.
- That data is attached to the first account that signs in on the device.
- `recordCheck` moves to `CheckRepository`, which runs on a background executor.

**C3. Save results and recover after a kill**
- Save the full result to Room as soon as it arrives.
- The jobId goes in `onSaveInstanceState`, so polling resumes if the process is killed.
- Recent rows can be tapped to reopen the saved verdict offline.
- Add "Clear history".
- History is per user. On logout it is hidden; on account deletion it is wiped.

**C4. Entitlement cache**
- `billing/EntitlementManager` caches `/me` so the app works offline.
- It refreshes on start, on resume, after each check, and after a payment deep link.
- HTTPS only: remove `usesCleartextTraffic`.

## Phase D: Paywall UX
- `PaywallActivity`: Free against Premium, monthly and yearly cards, a trial button if the user is still eligible, and a **"Test payment, no real money"** badge in sandbox.
- Checkout opens in a Custom Tab, with an intent-filter for `jachai://pay/result`.
- Result screen states:
  - success;
  - failed ("Payment didn't go through. You weren't charged." with Retry);
  - cancelled.
- The app always re-reads the status from `/me`, whatever the deep link says.
- Entry points: a 402, turning on the bubble without Premium, the monthly/all-time insights, the Profile plan card, and signup (B2).
- Expired: a banner, "Your Premium ended on {date}. Renew to keep unlimited checks." The app falls back to free and keeps all data.
- Counter on the Text and Media tabs: "3 of 5 free checks left today", and when used up, "Next free check at 4:15 PM" in local time.

## Phase E: Analytics (Insights)
- Profile stats become **Insights**, with a This week / This month / All time switch.
- `data/StatsAggregator`: pure Java, takes the checks, a `ZoneId` and "now".
  - Each check is bucketed by its saved zone, so moving to another time zone doesn't shift past days.
  - Each view gives totals, fakes, real, unsure, and a breakdown by kind.
- Generalise `ui/WeekBars.java` into `BarChart`:
  - 7 daily bars, 4 or 5 weekly bars, or 12 monthly bars;
  - bar width computed from the view width;
  - labels thinned out below 360dp;
  - a full contentDescription.
- Free users get the week view. Month and all-time show a blurred preview with Upgrade.

## Phase F: Edge cases and other ways people use the app
| Case | Fix |
|---|---|
| No internet | `NetworkMonitor`. Offline banner; check, signup and pay buttons show "You're offline"; history still works. |
| Double taps | `SingleClick` debounce, buttons disabled while a request runs, `singleTop` VerdictActivity, plus the Idempotency-Key. Covers the OTP and Pay buttons too. |
| Slow upload uses up the poll budget | Start `MAX_WAIT_MS` after the upload finishes. |
| `status=="error"` | Stop polling and show the error screen. |
| Empty or wrong input | Text: trim it; whitespace or emoji only counts as empty; hint under 10 characters. Media: unsupported or broken files are refused before upload. Signup: phone and email checked as typed. OTP: wrong or expired code gets a clear message. |
| OTP never arrives | Resend after 60 s, or switch to email. |
| New user with no data | Empty states everywhere, plus onboarding. |
| Notifications blocked | On Android 13+, ask for `POST_NOTIFICATIONS` in context. If refused, the switch shows the real state and links to system settings. |
| Failed or cancelled payment | Phase D. Pending payments are settled through the IPN. |
| Time zone changes | Rolling quota, per-check zone, and `next_free_at` shown in the current local time. |
| Process killed, or phone rotated | C3. |
| 401 / 402 / 429 / 5xx | Each gets its own message: 401 → log in again, 402 → paywall. |
| Same account on two phones | Allowed: a session per device. Premium follows the account. |

Other ways people use the app, besides the main tab: sharing in from WhatsApp or Facebook, pasting from the clipboard, the bubble, reopening a past verdict, and sending a verdict back to the family group (G2).

## Phase G: Accessibility, ease of use, wow factor

**G1. Onboarding** (3 pages before signup, skippable)
1. Why Jachai exists.
2. What you get.
3. Privacy, plus the free plan and trial.

Before each system prompt (overlay, screen capture, notifications, SMS read), a plain-language screen explains why it is needed.

**G2. Wow details**
- Verdict reveal animation with haptic. Respects the vibrate setting and the system "remove animations" setting.
- **Read aloud**: Android TextToSpeech in Bangla or English. Hidden if the phone has no voice for that language.
- **Share verdict card**: a branded image, "Checked with Jachai: FALSE", sent back to WhatsApp or Facebook.

**G3. Accessibility pass**
- Add an Extra large text size (×1.3).
- Everything at least 16sp, touch targets at least 48dp.
- Add a contentDescription to the verdict icon.
- TalkBack walkthrough of every screen, signup and OTP included.
- Contrast check of the new screens.

## Phase H: No demo-level features
**Settings**
- Notifications: a real switch with sub-options (weekly summary, plan reminders), saved.
- Privacy policy: `assets/privacy.html`, updated for accounts (what we store: name, phone, email; why; how to delete).
- Contact us: an email intent.
- Theme: add a "System" option.

**Remove**
- "Guest", "Accounts are coming soon", every "Coming soon" string, and `server_url_hint`.
- The `YOUR-BACKEND` Gradle fallback.
- The Server URL field, except in debug builds.

**Release build**
- `minifyEnabled true` with keep rules.
- No debug-key fallback.
- The `demo` build type never ships.

**Notifications** (WorkManager)
- `WeeklySummaryWorker`: Sunday, 7 PM local time.
- `PlanReminderWorker`: 2 days before the trial or Premium ends, and on the expiry day.
- Three channels: Summary, Plan, Bubble. The bubble notification gets a "Turn off" action.

**Strings**: Bangla and English versions for every new string.

## Phase I: Target group and the smaller bubble

**I1. Target group**
- `docs/TARGET_GROUP.md`: primary user, buyer, use cases, pricing, what "global" means later.
- Align `README.md`, `docs/SUBMISSION.md` and the pricing in the docs portal to ৳149 a month / ৳1,200 a year.
- Copy speaks to "protect your parents" as well.

**I2. Smaller bubble** (`bubble/BubbleService.java:101`, `:224`)
- Size from 60dp to **44dp** visible, padding from 7dp to 5dp, with a 48dp touch area.
- At rest: 70% opaque and docked half off the screen edge.

## Order of work
0. Copy the plan into `PLAN.md`.
1. Backend: A1, A2, A3, A4 and A6 (tests green).
2. Android: auth (B) and the data layer (C).
3. Paywall (D), Insights (E), edge cases (F).
4. Polish: G, H, I. The bubble (I2) can go anytime.
5. Release build and the full test run below.

## What I need from you
- **SSLCommerz sandbox credentials** (store ID and password).
- **An SMS provider for the OTP codes**: SSL Wireless or BulkSMSBD (Bangladesh), or Twilio (global). Until one is chosen, `OTP_DEV_ECHO` shows the code on screen.
- **An SMTP account for the email codes**, for example a Gmail app password, Resend or Brevo.
- **A support email address** for Contact us.
- **A Railway volume** for `/data`.

## Verification
- **Backend**: `cd backend; .venv\Scripts\python -m pytest -q`, all green. Then run real sandbox payments for success, fail and cancel.
- **Android JVM tests** (new `app/src/test/`): StatsAggregator (time zones, month boundaries), phone/email validation, quota countdown text, legacy prefs import.
- **Room migration test**: `MigrationTestHelper`.
- **On a device or emulator**:
  - New install: onboarding → signup → OTP → pick Free → 5 checks → 402 paywall.
  - Second account: signup → trial → unlimited checks.
  - Signup → Premium → SSLCommerz sandbox test card → Premium is active.
  - Log in on a second emulator: Premium is restored.
  - Move the clock past expiry: the expired banner appears and free limits come back.
  - Airplane mode: offline states.
  - Double-tap Check and Verify: one job only.
  - Change the time zone: stats and the next free check time stay correct.
  - Notifications denied, then allowed.
  - Kill the app mid-poll and reopen it.
  - Update over `dist/Jachai-0.4.0.apk`: the old stats carry over to the new account.
  - Delete account: data is wiped.
  - TalkBack with Extra large text.
  - The bubble is smaller and still easy to tap.
  - Charts fit at 360dp width.
- **Search the release resources** for "coming soon", "Guest", "YOUR-", "lorem" and "mock": no matches.

---

## Addendum (17 Dec 2026): shurjoPay sandbox as a second gateway

**Why:** `sandbox.sslcommerz.com` and `developer.sslcommerz.com` (103.26.139.87) stopped answering on ports 80 and 443,
both from Bangladesh and from abroad, so no sandbox store could be registered or tested. Approved by the owner on
17 Dec 2026.

**What changed**
- `PAYMENT_PROVIDER=shurjopay|sslcommerz` (default `sslcommerz`) picks the gateway; SSLCommerz code is unchanged.
- shurjoPay flow in `app/payments.py`: `get_token` → `secret-pay` (customer `order_id` = our `tran_id`) →
  browser checkout (bKash, Nagad, Rocket, cards, banking) → `GET /pay/sp/return|cancel?order_id=` →
  `verification` must say `sp_code` 1000 with the same order, currency and amount → Premium extended once.
- shurjoPay has no IPN, so `GET /pay/status/{tran_id}` re-verifies a pending shurjoPay order.
- `payments.val_id` stores `sp:<shurjoPay order id>`; SSLCommerz callbacks ignore those rows so a forged callback
  can't overwrite the reference.
- App copy (fine print, privacy policy, both languages) names "the payment gateway" instead of SSLCommerz only.

**Verification:** `tests/test_payments_shurjopay.py` (paid once, tampered amount/currency/order, forged order,
unfinished, declined, cancel-can't-undo-payment, outage, status re-check). Live run against
`sandbox.shurjopayment.com` with the shared sandbox login: session created, cancel path verified. Still to do on the
emulator: one paid, one failed and one cancelled checkout.

## Addendum: UI refresh (Dec 2026)

Approved by the user ("make it look slick like an Apple app... go ahead").

- Palette: neutral grouped surfaces (#F2F2F7 / #0E0E0F), black "ink" primary buttons, one blue accent (#8CA8F9 dot, #3557D6 for text on light).
- Onboarding: three illustrated scenes (forwarded hoax message, photo check, dark free-checks pass), swipeable, shorter copy.
- Plan screen: dark "Premium includes" pass, yearly/monthly radio options, single "Pay" button; sandbox badge removed.
- Profile: centered header, compact plan row, one insights card, grouped Account and danger sections.
- Floating nav: re-checked on resume and window focus, keyboard hidden on pause, so returning from checkout can't leave it hidden.
- Direction from the unslop skill by @heydamir (CC BY 4.0).

## Addendum: sign up with a phone or an email (Dec 2026)

Requested by the user: show only the chosen contact and only its code.

- Backend: `/auth/signup/*` accepts a phone, an email, or both; only the given ones get a code. Login, deletion and payments handle accounts with one contact (gateways get placeholder details for the missing one).
- App: a Mobile number / Email switch on sign-up; the code screen shows only the matching code and tip.

## Addendum: hidden developer server menu (Dec 2026)

Approved by the user. Hold the headline on the first screen or Log in for 5 s to open *Developer settings* and set,
test or reset the server address without logging in. Works in release builds too, without a PIN (user's choice); release
builds now honour the saved address. Dialogs use the plain surface colour (no primary tint).

## Addendum: one language on the check screens (Dec 2026)

Approved wording (user). The checking and result screens, with their errors and limit messages, show only the app's
language, without card headings. Server titles and "Why" texts are shorter (`explain.py`, `jobs.py`); the API still
sends both `en` and `bn`. The duplicate known-hoax claim box is dropped, because the "Why" line quotes it.
