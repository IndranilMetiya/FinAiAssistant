"""Amount evidence from transaction phrases, not arbitrary balances or limits."""
import re
from decimal import Decimal, InvalidOperation
from transaction_parser import AXIS_CARD

CURRENCY = r"(?:INR\b|Rs\.?|₹)"
AMOUNT = r"(?P<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)"
ACTION = r"(?:debited|credited|spent|paid|received|withdrawn|transferred)"
PATTERNS = (
    AXIS_CARD,
    re.compile(rf"{CURRENCY}\s*{AMOUNT}\s+(?:(?:has been|was|is)\s+)?{ACTION}\b", re.I),
    re.compile(rf"\b{ACTION}\s+(?:(?:by|with|for|of|amount of)\s+)?{CURRENCY}\s*{AMOUNT}", re.I),
    re.compile(rf"\bhas been used for a transaction of\s+{CURRENCY}\s*{AMOUNT}", re.I),
)
VALID_NUMBER = re.compile(r"(?:\d+|\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})+,\d{3})(?:\.\d{1,2})?")


def verify_amount_evidence(email_body, extracted_amount):
    text = " ".join((email_body or "").split())
    matches = {}
    try:
        expected = Decimal(str(extracted_amount))
        if not expected.is_finite() or expected <= 0:
            return "MISMATCH"
        for pattern in PATTERNS:
            for match in pattern.finditer(text):
                raw = match["amount"]
                if not VALID_NUMBER.fullmatch(raw):
                    return "AMBIGUOUS"
                matches[match.span("amount")] = Decimal(raw.replace(",", ""))
    except (InvalidOperation, ValueError, TypeError):
        return "MISMATCH"
    if not matches:
        return "NOT_FOUND"
    if len(matches) != 1:
        return "AMBIGUOUS"
    return "MATCHED" if next(iter(matches.values())) == expected else "MISMATCH"
