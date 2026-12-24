#!/usr/bin/env bash
# One-time setup of the Jachai backend on an Ubuntu VPS (Hostinger KVM or any other).
#
#   sudo bash deploy/setup.sh                 # no domain: uses https://<your-ip>.sslip.io
#   sudo bash deploy/setup.sh api.example.com # your own domain, once its DNS A record points here
#
# Safe to run again: it keeps backend/.env and the database, and only rebuilds what changed.
set -euo pipefail

cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
ENV_FILE="$ROOT/backend/.env"

if [ "$(id -u)" -ne 0 ]; then
  echo "Run it as root: sudo bash deploy/setup.sh" >&2
  exit 1
fi

# 1. Docker
if ! command -v docker >/dev/null 2>&1; then
  echo "==> Installing Docker"
  curl -fsSL https://get.docker.com | sh
fi

# 2. The public address
if [ -n "${1:-}" ]; then
  SITE="$1"
else
  IP="$(curl -4 -fsS https://api.ipify.org)"
  SITE="${IP//./-}.sslip.io"   # sslip.io turns 1-2-3-4.sslip.io into 1.2.3.4, no setup needed
fi
echo "==> Server address: https://$SITE"

# 3. backend/.env
if [ ! -f "$ENV_FILE" ]; then
  cp "$ROOT/backend/.env.example" "$ENV_FILE"
  CREATED=1
  echo "==> No backend/.env found, made one from .env.example"
fi
sed -i 's/\r$//' "$ENV_FILE"   # a file copied from Windows has CRLF line ends

set_env() {
  if grep -q "^$1=" "$ENV_FILE"; then
    sed -i "s|^$1=.*|$1=$2|" "$ENV_FILE"
  else
    printf '%s=%s\n' "$1" "$2" >> "$ENV_FILE"
  fi
}
get_env() { grep "^$1=" "$ENV_FILE" | tail -n 1 | cut -d= -f2- || true; }

set_env PUBLIC_BASE_URL "https://$SITE"   # where the payment page sends the browser back to
if [ -z "$(get_env OTP_SECRET)" ]; then
  set_env OTP_SECRET "$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 43)"
fi
if [ "${CREATED:-0}" = 1 ]; then
  set_env OTP_DEV_ECHO true   # no SMS or email set up yet: show sign-in codes in the app
  set_env ENABLE_ML true
fi
printf 'SITE_ADDRESS=%s\n' "$SITE" > .env

# 4. Firewall (Hostinger's own firewall in hPanel must allow 80 and 443 too, if you turned it on)
if command -v ufw >/dev/null 2>&1 && ufw status | grep -q "Status: active"; then
  ufw allow 80/tcp >/dev/null
  ufw allow 443/tcp >/dev/null
fi

# 5. Build and start (the first build downloads the AI model: about 10 minutes)
echo "==> Building and starting (first time takes about 10 minutes)"
docker compose up -d --build

# 6. Wait until it answers over HTTPS
echo "==> Waiting for https://$SITE/health"
for _ in $(seq 1 60); do
  if curl -fsS "https://$SITE/health" >/dev/null 2>&1; then
    echo
    echo "Jachai is live: https://$SITE"
    echo "Put this link in the app: hold the headline on the Welcome or Login screen for 5 seconds."
    exit 0
  fi
  sleep 10
done
echo "Not answering yet. See the logs with: cd $ROOT/deploy && docker compose logs --tail 100" >&2
exit 1
