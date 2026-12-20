import re
from decimal import Decimal
from datetime import datetime
from zoneinfo import ZoneInfo
from email.utils import parseaddr

from schemas import EmailRequest, TransactionResponse


def extract_transaction(
        email: EmailRequest
) -> TransactionResponse | None:

    sender = parseaddr(email.sender)[1].lower()

    if sender != "credit_cards@icici.bank.in":
        return None

    if "transaction alert" not in email.subject.lower():
        return None

    pattern = (
        r"has been used for a transaction of INR\s+"
        r"(?P<amount>[\d,]+(?:\.\d{1,2})?)\s+"
        r"on\s+(?P<date>[A-Za-z]{3}\s+\d{1,2},\s+\d{4})"
        r"\s+at\s+(?P<time>\d{2}:\d{2}:\d{2})\."
        r"\s+Info:\s+(?P<merchant>.+?)\.(?=\s|$)"
    )

    match = re.search(pattern, email.body, re.IGNORECASE)

    if not match:
        return None

    amount = Decimal(
        match.group("amount").replace(",", "")
    )

    if amount <= 0:
        return None

    transaction_date = datetime.strptime(
        f"{match.group('date')} {match.group('time')}",
        "%b %d, %Y %H:%M:%S"
    ).replace(tzinfo=ZoneInfo("Asia/Kolkata"))

    return TransactionResponse(
        sourceMessageId=email.id,
        amount=amount,
        currency="INR",
        merchant=match.group("merchant").strip(),
        transactionDate=transaction_date,
        transactionType="DEBIT",
        paymentMethod="CREDIT_CARD",
        source="GMAIL"
    )