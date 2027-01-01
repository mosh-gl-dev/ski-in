"""The admin's alert by mail (spec 12, "מדדי בריאות": a metric in "תקלה" for 5 minutes sends the admin one message).

The rule of when a message is due is with the metric (skiin/weather.py, `watch`); this is only the sending. Standard
library only (smtplib), and set up from the environment: without `ALERT_MAIL_TO` and `ALERT_SMTP_HOST` nothing is
sent and the alert stays a log line and the red bar of the admin view. A message carries the metric's name and how
long it has failed: never a site, an account or a position.

| Setting | What |
|---|---|
| `ALERT_MAIL_TO` | the admin's address |
| `ALERT_MAIL_FROM` | the sender (default: the same address) |
| `ALERT_SMTP_HOST`, `ALERT_SMTP_PORT` | the mail service (port 587 by default; STARTTLS always) |
| `ALERT_SMTP_USER`, `ALERT_SMTP_PASSWORD` | its sign-in, when it asks for one |
"""
import os
import smtplib
from email.message import EmailMessage

TIMEOUT_S = 10                    # not in the spec


class Mail:
    def __init__(self, env=None, smtp=None, log=print):
        env = os.environ if env is None else env
        self.to = env.get('ALERT_MAIL_TO', '')
        self.sender = env.get('ALERT_MAIL_FROM', '') or self.to
        self.host = env.get('ALERT_SMTP_HOST', '')
        self.port = int(env.get('ALERT_SMTP_PORT', '') or 587)
        self.user = env.get('ALERT_SMTP_USER', '')
        self.password = env.get('ALERT_SMTP_PASSWORD', '')
        self.smtp = smtp or smtplib.SMTP               # injected in the tests: no network there
        self.log = log

    @property
    def configured(self):
        return bool(self.to and self.host)

    def send(self, subject, text):
        """True when the mail service took the message. A failure is logged by its kind only and never raised: the
        alert must not stop the loop that found the fault."""
        if not self.configured:
            return False
        msg = EmailMessage()
        msg['Subject'], msg['From'], msg['To'] = subject, self.sender, self.to
        msg.set_content(text)
        try:
            with self.smtp(self.host, self.port, timeout=TIMEOUT_S) as s:
                s.starttls()                           # never in the clear: a service without it is refused
                if self.user:
                    s.login(self.user, self.password)
                s.send_message(msg)
            return True
        except Exception as e:                         # noqa: BLE001 - the mail service is outside: any failure
            self.log('alert mail: %s' % type(e).__name__)
            return False
