"""Delivers sign-in codes by SMS and email.

Senders are chosen from config. If SMS isn't configured, sms_available() is False and auth sends every code
by email instead. A failed send raises DeliveryError so the API can tell the user rather than wait forever.
"""
import logging
import smtplib
from email.message import EmailMessage

import httpx

from . import config

log = logging.getLogger(__name__)


class DeliveryError(Exception):
    pass


def sms_available() -> bool:
    if config.SMS_PROVIDER == "bulksmsbd":
        return bool(config.SMS_API_KEY and config.SMS_SENDER_ID)
    if config.SMS_PROVIDER == "twilio":
        return bool(config.TWILIO_ACCOUNT_SID and config.TWILIO_AUTH_TOKEN and config.TWILIO_FROM)
    return False


def email_available() -> bool:
    return bool(config.SMTP_HOST and config.SMTP_FROM)


def code_message(code: str) -> str:
    # The SMS Retriever API on Android reads codes from messages; keep the code first and plain.
    return (f"{code} is your Jachai code. It expires in {config.OTP_TTL_S // 60} minutes. Don't share it.\n"
            f"{code} আপনার যাচাই কোড। কাউকে বলবেন না।")


def send_sms(phone: str, text: str):
    if not sms_available():
        raise DeliveryError("SMS is not configured")
    try:
        if config.SMS_PROVIDER == "bulksmsbd":
            r = httpx.post("https://bulksmsbd.net/api/smsapi", timeout=10, data={
                "api_key": config.SMS_API_KEY, "senderid": config.SMS_SENDER_ID,
                "number": phone.lstrip("+"), "message": text,
            })
            r.raise_for_status()
            body = r.json()
            if str(body.get("response_code")) != "202":
                raise DeliveryError(f"bulksmsbd: {body}")
        else:
            r = httpx.post(
                f"https://api.twilio.com/2010-04-01/Accounts/{config.TWILIO_ACCOUNT_SID}/Messages.json",
                auth=(config.TWILIO_ACCOUNT_SID, config.TWILIO_AUTH_TOKEN), timeout=10,
                data={"From": config.TWILIO_FROM, "To": phone, "Body": text},
            )
            r.raise_for_status()
    except DeliveryError:
        raise
    except Exception as exc:
        log.warning("sms to %s failed: %r", mask_phone(phone), exc)
        raise DeliveryError("SMS send failed") from exc


def send_email(to: str, subject: str, text: str):
    if not email_available():
        raise DeliveryError("Email is not configured")
    msg = EmailMessage()
    msg["From"], msg["To"], msg["Subject"] = config.SMTP_FROM, to, subject
    msg.set_content(text)
    try:
        with smtplib.SMTP(config.SMTP_HOST, config.SMTP_PORT, timeout=15) as s:
            s.starttls()
            if config.SMTP_USER:
                s.login(config.SMTP_USER, config.SMTP_PASS)
            s.send_message(msg)
    except Exception as exc:
        log.warning("email to %s failed: %r", mask_email(to), exc)
        raise DeliveryError("Email send failed") from exc


def deliver_code(channel: str, target: str, code: str):
    """Sends a code. With OTP_DEV_ECHO and no sender configured, logs instead (the API echoes the code)."""
    configured = sms_available() if channel == "sms" else email_available()
    if not configured and config.OTP_DEV_ECHO:
        log.info("dev echo: %s code for %s", channel, mask_phone(target) if channel == "sms" else mask_email(target))
        return
    if channel == "sms":
        send_sms(target, code_message(code))
    else:
        send_email(target, "Your Jachai code", code_message(code))


def mask_phone(phone: str) -> str:
    return phone[:4] + "•" * max(0, len(phone) - 7) + phone[-3:] if len(phone) > 7 else "•••"


def mask_email(email: str) -> str:
    name, _, domain = email.partition("@")
    return (name[:1] + "•••" + "@" + domain) if domain else "•••"
