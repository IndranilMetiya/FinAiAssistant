from decimal import Decimal, InvalidOperation
from datetime import datetime


def validate_transaction(data):

    errors = []

    if not data.get("isTransaction"):
        return ["No transaction identified"]

    # Validate amount
    try:
        amount = Decimal(str(data.get("amount")))

        if not amount.is_finite() or amount <= 0:
            errors.append("Invalid amount")

    except (InvalidOperation, ValueError):
        errors.append("Invalid amount")

    # Validate currency
    if data.get("currency") != "INR":
        errors.append("Unsupported currency")

    # Validate merchant
    if not (data.get("merchant") or "").strip():
        errors.append("Merchant is missing")

    # Validate transaction type
    if data.get("transactionType") not in [
        "DEBIT", "CREDIT"
    ]:
        errors.append("Invalid transaction type")

    # Validate payment method
    if data.get("paymentMethod") not in [
        "UPI",
        "CREDIT_CARD",
        "DEBIT_CARD",
        "CARD",
        "BANK_TRANSFER",
        "OTHER"
    ]:
        errors.append("Invalid payment method")

    # Validate transaction date
    try:
        date = datetime.fromisoformat(
            data.get("transactionDate")
        )

        if date.utcoffset() is None:
            errors.append("Missing timezone")

    except (ValueError, TypeError):
        errors.append("Invalid transaction date")

    return errors