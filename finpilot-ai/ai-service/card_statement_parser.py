"""Credit card statement rows. Local rules only; nothing is stored or logged.

A card statement has no running balance. The rows are confirmed together instead:
they must add up to the totals the bank printed. Otherwise "verified" is False and
the caller must ask the user to compare the amounts.
"""
import hashlib
import re
from collections import Counter
from decimal import Decimal

from transaction_categorizer import CARD_BILL, categorize_transaction

CARD_STATEMENT = re.compile(r"\b(?:minimum|total)\s*(?:amount|payment)\s*due\b|\btotal\s*dues\b", re.I)
NUMBER = r"(?:\d{1,3}(?:,\d{2,3})+\.\d{2}|\d+\.\d{2})"
AMOUNT = re.compile(rf"(?<![\d.,/])({NUMBER})(?![\d.,/%])")
LAST_AMOUNT = re.compile(
    rf"(?<![\w.,/])(\+\s?|-)?(?:(?:₹|`|Rs\.?|INR|C)\s*)?({NUMBER})\s*(CR|DR|C|D)?\.?\s*[l●•]?\s*$", re.I)
CARD_NUMBER = re.compile(r"(?<![\w*])(?=[\dX* -]*[X*])(?:[\dX*]{4}[ -]?){3}(\d{4})(?!\w)", re.I)
SERIAL = re.compile(r"^\d{8,}\s+")
PAYMENT = re.compile(r"\bPAYMENT\b|\bAUTO ?(?:DEBIT|PAY)\b|\bBBPS\b|\b(?:NEFT|IMPS|RTGS|NACH)\b", re.I)
NOT_PAYMENT = re.compile(r"\b(?:REFUND|REVERSAL|REVERSED|CASHBACK|REWARD)", re.I)
MAX_LINES = 4


def value(text):
    return Decimal(text.replace(",", ""))


def parse_card(text, date_pattern, to_date):
    """Return (rows, verified). A row is (day, kind, amount, description, last four card digits)."""
    # Some layouts print a summary column to the left of the payments.
    start = re.compile(r"(?:^|\s{2,})(?:\d{1,4}[ .)]+)?" + date_pattern)
    leading = re.compile(r"^[\s|]*(?:" + date_pattern + r")?[\s|]*(?:\d{1,2}:\d{2}(?::\d{2})?(?:\s*[AP]M)?)?[\s|]*", re.I)
    points = re.search(r"reward\s*point", text, re.I) is not None
    rows, day, parts, card = [], None, [], None

    for line in text.splitlines():
        number = CARD_NUMBER.search(line)
        if number:
            card = number[1]
        match = start.search(line)
        found = to_date(match) if match else None
        if found:
            day, parts = found, [leading.sub("", line[match.end():], count=1)]
        elif day and line.strip():
            parts.append(line.strip())
        if not day:
            continue
        joined = " ".join(" ".join(parts).split())
        amount = LAST_AMOUNT.search(joined)
        if amount:
            description = describe(joined[:amount.start()], points)
            # A second date means a loan or offer table, not a payment.
            if re.search(r"[A-Za-z]{2}", description) and not re.search(date_pattern, description) and value(amount[2]):
                credit = (amount[3] or "").upper().startswith("C") or bool(amount[1])
                rows.append((day, "CREDIT" if credit else "DEBIT", value(amount[2]), description, card))
            day, parts = None, []
        elif len(parts) >= MAX_LINES:
            day, parts = None, []

    cards = {m[1] for m in CARD_NUMBER.finditer(text)}
    if len(cards) == 1:
        only = next(iter(cards))
        rows = [(*row[:4], only) for row in rows]
    return rows, adds_up(rows, text)


def describe(text, points):
    text = SERIAL.sub("", text.strip(" |"))
    # Foreign amount, then reward points, sit between the description and the amount.
    text = re.sub(rf"\s+(?:[A-Z]{{3}}\s*)?{NUMBER}(?:\s*[A-Z]{{3}})?$", "", text)
    if points:
        text = re.sub(r"\s+[+-]?\s?\d{1,6}$", "", text)
    return re.sub(r"\s+(?:IN|IND)$", "", text).strip(" |-+")


def adds_up(rows, text):
    printed = Counter(value(a) for a in AMOUNT.findall(text))
    printed -= Counter(row[2] for row in rows)
    debits = sum((r[2] for r in rows if r[1] == "DEBIT"), Decimal(0))
    credits = sum((r[2] for r in rows if r[1] == "CREDIT"), Decimal(0))
    if not rows:
        return False
    if (not debits or debits in printed) and (not credits or credits in printed):
        return True
    # Previous balance + spending - payments = total due.
    return any(before + debits - credits in printed for before in printed)


def card_rows(rows):
    result, seen = [], Counter()
    for day, kind, amount, description, card in rows:
        identity = f"card|{card}|{day}|{kind}|{amount}|{re.sub(r'[^A-Z0-9]', '', description.upper())}"
        seen[identity] += 1
        if kind == "CREDIT" and PAYMENT.search(description) and not NOT_PAYMENT.search(description):
            category = CARD_BILL
        else:
            category = categorize_transaction(description, "", "CREDIT_CARD", kind)
            # A fee that mentions the card is spending, not a bill payment.
            category = "UNCATEGORIZED" if category == CARD_BILL else category
        result.append({
            "key": hashlib.sha256(f"{identity}|{seen[identity]}".encode()).hexdigest(),
            "amount": str(amount), "merchant": description[:100], "transactionDate": f"{day}T00:00:00+05:30",
            "transactionType": kind, "paymentMethod": "CREDIT_CARD", "upiId": None, "referenceNumber": None,
            "category": category, "accountLast4": card,
        })
    return result
