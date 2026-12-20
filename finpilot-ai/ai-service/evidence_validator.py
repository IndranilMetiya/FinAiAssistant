import re
from decimal import Decimal


currency = r"(?:INR|Rs\.?|₹)"

amount = r"(?P<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)"

patterns = [
    rf"{currency}\s*{amount}\s+(?:was\s+)?(?:debited|credited|spent|paid)\b",

    rf"\btransaction\s+of\s+{currency}\s*{amount}"
]


def verify_amount_evidence(email_body, extracted_amount):

    candidates = set()

    for pattern in patterns:

        matches = re.finditer(
            pattern,
            email_body,
            re.IGNORECASE
        )

        for match in matches:

            value = match.group("amount")
            value = value.replace(",", "")

            candidates.add(Decimal(value))

    if not candidates:
        return "NOT_FOUND"

    if len(candidates) > 1:
        return "AMBIGUOUS"

    expected_amount = Decimal(str(extracted_amount))

    if expected_amount in candidates:
        return "MATCHED"

    return "MISMATCH"