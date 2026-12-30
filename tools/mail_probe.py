"""Offline M00 transport simulation. No HTTP, OAuth, account access or real recipients."""
import base64
import hashlib
import sqlite3
from email import policy
from email.message import EmailMessage
from email.parser import BytesParser

LIMIT = 8 * 1024**2
HEADER = b"FinStock:pilot:1\n"


def raw_message(envelope):
    # The producer checks authenticity. This boundary only checks format and size.
    if not (envelope.startswith(HEADER) and len(HEADER) + 32 <= len(envelope) <= LIMIT):
        raise ValueError("Invalid pilot envelope")
    message = EmailMessage(policy=policy.SMTP)
    message["To"] = message["From"] = "pilot@example.invalid"
    message["Subject"] = "FinStock / копия журнала"
    message.set_content("Тестовая копия. Код восстановления хранится отдельно.")
    message.add_attachment(envelope, maintype="application", subtype="octet-stream",
                           filename="journal.fsb")
    return {"raw": base64.urlsafe_b64encode(message.as_bytes()).decode("ascii")}


def receive(request):
    msg = BytesParser(policy=policy.default).parsebytes(base64.urlsafe_b64decode(request["raw"]))
    item, = msg.iter_attachments()
    if msg.defects or item.get_filename() != "journal.fsb" or item.get_content_type() != "application/octet-stream":
        raise ValueError("Invalid message")
    return item.get_payload(decode=True)


class Outbox:
    """Single worker. Reopening after process death requires checking an interrupted delivery."""
    def __init__(self, path):
        self.db = sqlite3.connect(path)
        with self.db:
            self.db.execute("""CREATE TABLE IF NOT EXISTS queue (
                week TEXT PRIMARY KEY, digest TEXT, data BLOB, state TEXT,
                retry_at INTEGER DEFAULT 0, attempts INTEGER DEFAULT 0)""")
            self.db.execute("UPDATE queue SET state='unknown' WHERE state='sending'")

    @staticmethod
    def slot(day):
        year, week, _ = day.isocalendar()
        return f"{year:04d}-{week:02d}"

    def enqueue(self, day, envelope):
        raw_message(envelope)
        digest = hashlib.sha256(envelope).hexdigest()
        week = self.slot(day)
        with self.db:
            self.db.execute("INSERT OR IGNORE INTO queue(week,digest,data,state) VALUES(?,?,?,'pending')",
                            (week, digest, envelope))
            if self.db.execute("SELECT digest FROM queue WHERE week=?", (week,)).fetchone()[0] != digest:
                raise ValueError("A different snapshot already exists for this week")

    def retry_after_consent(self, day):
        with self.db:
            self.db.execute("UPDATE queue SET state='pending' WHERE week=? AND state='auth'", (self.slot(day),))

    def tick(self, day, now, online, transport):
        slot = self.slot(day)
        row = self.db.execute("SELECT state,data,retry_at,attempts,digest FROM queue WHERE week=?", (slot,)).fetchone()
        if row is None:
            return "absent"
        state, blob, due, attempts, digest = row
        if state != "pending" or due > now or not online:
            return state
        if hashlib.sha256(blob).hexdigest() != digest:
            raise ValueError("Local copy damaged")
        request = raw_message(blob)
        with self.db:
            if not self.db.execute("UPDATE queue SET state='sending',attempts=attempts+1 WHERE week=? AND state='pending'",
                                   (slot,)).rowcount:
                return "busy"
        try:
            status, message_id = transport(request)
        except OSError:
            status, message_id = None, None
        if status == 200 and message_id:
            state, blob = "sent", None
        elif status == 429:
            state, due = "pending", now + min(3600, 60 * 2**min(attempts, 6))
        elif status == 401:
            state = "auth"
        elif status in (400, 403, 413):
            state = "review"
        else:
            state = "unknown"
        with self.db:
            self.db.execute("UPDATE queue SET state=?,data=?,retry_at=? WHERE week=?", (state, blob, due, slot))
        return state
