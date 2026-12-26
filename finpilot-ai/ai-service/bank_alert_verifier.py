"""Local, fail-closed verification of one supported ICICI alert template.

No trust in caller-supplied Authentication-Results or From headers alone.
The RAW MIME is never persisted or sent to Gemini.
"""
import base64
import hashlib
import re
from datetime import datetime, timezone, timedelta
from decimal import Decimal
from email import policy
from email.parser import BytesParser
from email.utils import parsedate_to_datetime, getaddresses

from pydantic import BaseModel, Field

from schemas import EmailRequest
from transaction_parser import extract_transaction, ICICI
from evidence_validator import verify_amount_evidence


BANK_ADDRESS = "credit_cards@icici.bank.in"
BANK_DOMAIN = "icici.bank.in"
MAX_RAW_LENGTH = 350000


class BankVerificationRequest(BaseModel):
    raw: str = Field(min_length=1, max_length=MAX_RAW_LENGTH)
    recipient: str
    messageId: str
    receivedAtEpochMillis: int
    amount: str
    merchant: str
    transactionDate: str


def result(reason, fingerprint=None):
    return {"verified": fingerprint is not None, "reason": reason, "fingerprint": fingerprint}


def _addresses(message, field):
    return [address.lower() for _, address in getaddresses(message.get_all(field, [])) if address]


def verify_bank_alert(req: BankVerificationRequest):
    try:
        raw = base64.b64decode(req.raw + "=" * (-len(req.raw) % 4), altchars=b"-_", validate=True)
        msg = BytesParser(policy=policy.default).parsebytes(raw)
        required = {"from", "to", "subject", "date", "message-id"}
        mime_fields = {"content-type", "content-transfer-encoding", "mime-version"}
        for name in required | mime_fields:
            values = msg.get_all(name, [])
            if len(values) > 1 or (name in required and len(values) != 1):
                return result("AMBIGUOUS_HEADERS")
        if msg.defects or _addresses(msg, "From") != [BANK_ADDRESS]:
            return result("UNSUPPORTED_SENDER")
        if _addresses(msg, "To") != [req.recipient.strip().lower()]:
            return result("RECIPIENT_MISMATCH")
        if "transaction alert" not in str(msg["Subject"]).lower():
            return result("UNSUPPORTED_SUBJECT")
        for part in msg.walk():
            if part.defects or part.get_content_maintype() == "message":
                return result("UNSUPPORTED_MIME")
            if any(len(part.get_all(name, [])) > 1 for name in mime_fields):
                return result("AMBIGUOUS_MIME")

        # Only use a signed text/plain representation for the narrow pilot.
        plain_parts = [
            p for p in msg.walk()
            if p.get_content_type() == "text/plain" and p.get_content_disposition() != "attachment"
        ]
        if len(plain_parts) != 1:
            return result("UNSUPPORTED_MIME")
        body = plain_parts[0].get_content()
        if not isinstance(body, str) or len(body) > 50000:
            return result("UNSUPPORTED_MIME")
        normalized = " ".join(body.split())
        if len(list(ICICI.finditer(normalized))) != 1:
            return result("AMBIGUOUS_BANK_FORMAT")

        mail_date = parsedate_to_datetime(str(msg["Date"]))
        tx_date = datetime.fromisoformat(req.transactionDate)
        received = datetime.fromtimestamp(req.receivedAtEpochMillis / 1000, timezone.utc)
        if mail_date.utcoffset() is None or tx_date.utcoffset() is None:
            return result("TIME_UNVERIFIED")
        if abs(mail_date - tx_date) > timedelta(hours=24) or abs(received - mail_date) > timedelta(hours=48):
            return result("TIME_UNVERIFIED")
        parsed = extract_transaction(EmailRequest(
            id=req.messageId, sender=str(msg["From"]), subject=str(msg["Subject"]),
            date=str(msg["Date"]), body=body, receivedAtEpochMillis=req.receivedAtEpochMillis,
        ))
        if (
            parsed is None or parsed.transactionType != "DEBIT"
            or parsed.paymentMethod != "CREDIT_CARD" or parsed.currency != "INR"
            or parsed.transactionTimeSource != "BANK_REPORTED"
            or parsed.amount != Decimal(req.amount) or parsed.merchant != req.merchant
            or parsed.transactionDate != tx_date
            or verify_amount_evidence(body, parsed.amount) != "MATCHED"
        ):
            return result("SIGNED_CONTENT_MISMATCH")

        # A missing signing library/DNS key never means a message is trusted.
        import dkim
        import dns.resolver
        signed_required = required | {h for h in mime_fields if msg.get(h) is not None}

        def dns_lookup(name, timeout=5):
            try:
                answers = dns.resolver.resolve(name.decode("ascii"), "TXT", lifetime=min(timeout, 5))
                records = [b"".join(answer.strings) for answer in answers]
                return records[0] if len(records) == 1 else None
            except Exception:
                return None

        for index, header in enumerate(msg.get_all("DKIM-Signature", [])[:5]):
            tags = {}
            malformed = False
            for field in str(header).split(";"):
                if not field.strip():
                    continue
                key, sep, value = field.strip().partition("=")
                if not sep or key in tags:
                    malformed = True
                    break
                tags[key] = value.strip()
            if malformed or tags.get("d", "").lower() != BANK_DOMAIN:
                continue
            if tags.get("a", "").lower() != "rsa-sha256" or "l" in tags:
                continue
            signed_headers = {h.strip().lower() for h in tags.get("h", "").split(":")}
            if not signed_required.issubset(signed_headers):
                continue
            # Use the corresponding signature index, not a different signature.
            if dkim.DKIM(raw, minkey=1024, timeout=5).verify(idx=index, dnsfunc=dns_lookup):
                fingerprint = hashlib.sha256(
                    (BANK_ADDRESS + "|" + str(msg["Message-ID"]).strip()).encode("utf-8")
                ).hexdigest()
                return result("VERIFIED_DKIM", fingerprint)
        return result("SIGNATURE_NOT_VERIFIED")
    except Exception:
        # Do not log sensitive contents, identifiers, raw headers, or body.
        return result("VERIFICATION_UNAVAILABLE")
