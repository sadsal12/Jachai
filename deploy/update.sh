#!/usr/bin/env bash
# Pull the latest code and restart the backend. Accounts, payments and the certificate are kept.
#   sudo bash deploy/update.sh
set -euo pipefail
cd "$(dirname "$0")/.."
git pull --ff-only
cd deploy
docker compose up -d --build
docker image prune -f >/dev/null
echo "Updated. Logs: cd $(pwd) && docker compose logs --tail 100"
