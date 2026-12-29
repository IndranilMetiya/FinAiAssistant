"""Identifiers printed in an alert: UPI ID, bank reference and masked account digits.

Each value is returned only when the text contains exactly one distinct value.
They are never guessed, because reconciliation relies on them.
"""
import re

FLAGS = re.IGNORECASE

# "name@bank". A following ".com" means it is an email address, not a UPI ID.
UPI_ID = re.compile(
    r"(?<![\w.@-])([A-Za-z0-9][\w.\-]{1,190}@[A-Za-z][A-Za-z0-9]{1,60})(?![\w@-]|\.[A-Za-z0-9])"
)
REFERENCE = re.compile(
    r"\b(?:refno|ref(?:erence)?|rrn|utr|upi|imps|neft|rtgs)\b[\s.:#/-]*"
    r"(?:(?:no|number|id|ref|refno|reference|transaction|txn|is|p2[am])\b[\s.:#/-]*){0,4}"
    r"([A-Z]{0,6}\d[A-Z0-9]{7,21})\b",
    FLAGS,
)
ACCOUNT = re.compile(
    r"\b(?:a/c|ac|acct|account|card)\b\.?\s*"
    r"(?:(?:no|number|ending|with|in|is)\b\.?\s*){0,3}"
    r"(?:[x*]+[\s-]*\d{0,14}?(\d{3,4})|(\d{4}))(?!\d|[.,]\d)\b",
    FLAGS,
)


def _only(values):
    distinct = set(values)
    return distinct.pop() if len(distinct) == 1 else None


def extract_identifiers(text):
    text = " ".join((text or "").split())
    return {
        "upiId": _only(m[1].lower() for m in UPI_ID.finditer(text)),
        "referenceNumber": _only(m[1].upper() for m in REFERENCE.finditer(text)),
        "accountLast4": _only(m[1] or m[2] for m in ACCOUNT.finditer(text)),
    }
