# Run the Jachai backend on a VPS

This sets up the backend on an Ubuntu VPS, such as a Hostinger KVM 2, so the app gets a fixed HTTPS link. Docker runs the API, and Caddy serves it over HTTPS with a free, auto-renewing certificate.

With no domain, the link is `https://<your-ip-with-dashes>.sslip.io`, for example `https://72-60-12-34.sslip.io`.

## First time

1. In Hostinger's hPanel, set the VPS operating system to **Ubuntu 24.04**. Note the server's IP address and root password.
2. From your PC, connect: `ssh root@<server-ip>`
3. On the server, get the code:
   ```
   git clone -b event-ready https://github.com/rumman999/Jachai.git
   cd Jachai
   ```
4. Copy your settings file to the server. In a second terminal **on your PC**:
   ```
   scp backend/.env root@<server-ip>:~/Jachai/backend/.env
   ```
   You can skip this step. The script then creates `backend/.env` from `.env.example`.
5. Back on the server, run:
   ```
   sudo bash deploy/setup.sh
   ```
   The script:
   - installs Docker
   - works out the link
   - sets `PUBLIC_BASE_URL` and `OTP_SECRET` in `backend/.env`
   - builds and starts everything
   - prints the link once it answers

   The first build takes about 10 minutes because it downloads the AI model.
6. In the app, hold the headline on the Welcome or Login screen for 5 seconds, paste the link and tap **Save & test**.

If you have a domain, point its A record at the server IP, then run `sudo bash deploy/setup.sh api.yourdomain.com`.

## Later

| To | Run, in `~/Jachai` |
|---|---|
| Update to the latest code | `sudo bash deploy/update.sh` |
| Change a setting | edit `backend/.env`, then `cd deploy && docker compose up -d` |
| See the logs | `cd deploy && docker compose logs -f --tail 100 api` |
| Restart | `cd deploy && docker compose restart` |
| Stop | `cd deploy && docker compose down` (data is kept) |

Accounts and payments live in the Docker volume `jachai-data`. They are kept across updates and restarts. Only `docker compose down -v` deletes them.
