"""Bank account and credit card statement (PDF) extraction. Local rules only.

The file, its passwords and its text are never stored or logged.

Layouts differ between banks, so column positions are not trusted. A row is accepted
only when the running balance proves both its amount and its direction:
previous balance +/- amount = new balance. Everything else is reported, not imported.
"""
import base64
import hashlib
import io
import logging
import re
from collections import Counter, namedtuple
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal
from typing import Annotated

from fastapi import APIRouter
from pydantic import BaseModel, Field

from card_statement_parser import CARD_STATEMENT, card_rows, parse_card
from payment_identifiers import UPI_ID
from transaction_categorizer import CARD_BILL, categorize_transaction

logger = logging.getLogger("uvicorn.error")
router = APIRouter()

IST = timezone(timedelta(hours=5, minutes=30))
MAX_PDF_BYTES = 5_000_000
MAX_PAGES = 100
MAX_TEXT = 2_000_000
MAX_ROWS = 2000

MONTHS = {name: i for i, name in enumerate(
    "jan feb mar apr may jun jul aug sep oct nov dec".split(), 1)}
DATE = r"(\d{1,2})(?:[/-](\d{1,2})[/-]|[ -]?([A-Za-z]{3})[a-z]{0,6}[ ,-]*)(\d{4}|\d{2})(?!\d)"
ROW_START = re.compile(r"^(?:\d{1,4}[ .)]+)?" + DATE)
LEADING_DATE = re.compile(r"^\s*" + DATE + r"(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?")
# A date broken over two or three lines: "12 Dec" and "2026", or "12-12-" and "26".
SPLIT_NAME = re.compile(r"^(\s*\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\b", re.M)
SPLIT_NUMBER = re.compile(r"^(\s*\d{1,2}[/-])\s*(\d{1,2}[/-])\s*(\d{4}|\d{2})\b", re.M)
# Narrow date columns: "12 Dec  12 Dec  TO TRANSFER ..." with "2026  2026 ..." on the next line.
SPLIT_YEARS = re.compile(
    r"^([ \t]*\d{1,2} [A-Za-z]{3})([ \t]+\d{1,2} [A-Za-z]{3})(?![A-Za-z]|[ ,-]*\d{4}\b)([^\n]*)\n[ \t]*(\d{4})[ \t]+(\d{4})\b", re.M)
MONEY = re.compile(
    r"(?<![\w.,/-])(-?)(?:(?:Rs\.?|INR|₹)\s*)?(\d{1,3}(?:,\d{2,3})+\.\d{2}|\d+\.\d{2})(?![\d.,/%])(?:\s*\(?(CR|DR)\b\)?)?", re.I)
OPENING = re.compile(
    r"(?:opening\s+balance|brought\s+forward|balance\s+b/?f|\bb/f\b|balance\s+as\s+on)[^\n]{0,80}?" + MONEY.pattern, re.I)
# Text that ends the last row on a page.
FOOTER = re.compile(
    r"^\s*(?:page\s+(?:no\.?\s*)?\d|statement\s+summary|closing\s+balance|opening\s+balance|brought\s+forward|"
    r"carried\s+forward|grand\s+total|total\b|this\s+is\s+a\s+computer|\*\*|--|txn\s+date|transaction\s+date|date\s)", re.I)
ACCOUNT = re.compile(r"\b(?:a/?c|account)\s*(?:no|number|num)?\b[\s.:#-]*([\dX*]{2,16}\d{4})\b", re.I)
IFSC = re.compile(r"\b([A-Z]{4})0[A-Z0-9]{6}\b")
BANKS = {"SBIN": "SBI", "HDFC": "HDFC Bank", "ICIC": "ICICI Bank", "UTIB": "Axis Bank", "KKBK": "Kotak Mahindra Bank",
         "PUNB": "Punjab National Bank", "BARB": "Bank of Baroda", "CNRB": "Canara Bank", "UBIN": "Union Bank",
         "IDIB": "Indian Bank", "YESB": "Yes Bank", "IDFB": "IDFC First Bank", "INDB": "IndusInd Bank",
         "BKID": "Bank of India", "FDRL": "Federal Bank", "IOBA": "Indian Overseas Bank", "UCBA": "UCO Bank"}
BANK_NAMES = re.compile(r"state bank of india|" + "|".join(re.escape(v) for v in BANKS.values() if v != "SBI"), re.I)

DEBIT_WORDS = re.compile(r"/DR/|\bTO TRANSFER\b|\bWDL\b|\bWITHDRAWAL\b|\bPURCHASE\b|\bDEBIT\b", re.I)
CREDIT_WORDS = re.compile(r"/CR/|\bBY TRANSFER\b|\bDEPOSIT\b|\bSALARY\b|\bCREDIT INTEREST\b|\bINTEREST CREDIT\b", re.I)

BILL = re.compile(r"\bCREDIT CARD\b|\bSBI ?CARDS?\b|\bCC ?(?:BILL|PAYMENT)\b|\bCRED ?CLUB\b|\bCRED\b(?!IT)", re.I)
FUND_PURCHASE = re.compile(r"\bMUTUAL FUND\b|\bINDIAN CLEARING CORP|\bICCL\b|\bNSE CLEARING\b|\bNSCCL\b|\bBSE STAR\b", re.I)
NOISE = {"UPI", "DR", "CR", "P2M", "P2A", "P2P", "IMPS", "NEFT", "RTGS", "MMT", "INB", "MOB", "TO", "BY", "TRANSFER",
         "PAYMENT", "PAY", "NA", "TO TRANSFER", "BY TRANSFER", "WDL TFR", "DEP TFR", "COLLECT", "MB", "NB"} | set(BANKS)

PREFIX = re.compile(r"^(?:(?:TO TRANSFER|BY TRANSFER|WDL TFR|DEP TFR|DEBIT|CREDIT(?! CARD)|ACH|NACH|ECS|DR|CR|INB|NEFT|RTGS|IMPS|POS|PURCHASE)\b[\s\-.]*)+", re.I)

Row = namedtuple("Row", "day text money")


class StatementRequest(BaseModel):
    pdf: str = Field(min_length=1, max_length=MAX_PDF_BYTES * 4 // 3 + 16)
    password: str | None = Field(default=None, max_length=128)
    passwords: list[Annotated[str, Field(max_length=128)]] = Field(default=[], max_length=200)

    def all_passwords(self):
        return ([self.password] if self.password else []) + self.passwords


def read_pages(encoded, passwords):
    """Return (status, [text versions], position of the password that opened it)."""
    from pypdf import PdfReader
    opened = None
    try:
        data = base64.b64decode(encoded, validate=True)
        if len(data) > MAX_PDF_BYTES or b"%PDF-" not in data[:1024]:
            return "UNREADABLE", [], None
        reader = PdfReader(io.BytesIO(data), strict=False)
        if reader.is_encrypted and not reader.decrypt(""):
            opened = next((i for i, value in enumerate(passwords) if value and reader.decrypt(value)), None)
            if opened is None:
                return ("PASSWORD_WRONG" if passwords else "PASSWORD_REQUIRED"), [], None
        if len(reader.pages) > MAX_PAGES:
            return "TOO_LARGE", [], opened
        versions = []
        for mode in ("layout", "plain"):
            try:
                text = "\n".join(page.extract_text(extraction_mode=mode) or "" for page in reader.pages)
            except Exception:
                continue
            if len(text) > MAX_TEXT:
                return "TOO_LARGE", [], opened
            versions.append(text)
        return ("READ", versions, opened) if any(v.strip() for v in versions) else ("NO_TEXT", [], opened)
    except Exception as ex:
        logger.info("STATEMENT_UNREADABLE: type=%s", type(ex).__name__)
        return "UNREADABLE", [], opened


def to_date(match):
    day, month, name, year = match.groups()[:4]
    month = int(month) if month else MONTHS.get(name.lower())
    if month is None:
        return None
    try:
        value = date(int(year) + (2000 if len(year) == 2 else 0), month, int(day))
    except ValueError:
        return None
    return value if date(1990, 1, 1) <= value <= datetime.now(IST).date() else None


def to_money(match):
    """Signed amount: an overdrawn (DR) balance is negative."""
    value = Decimal(match[2].replace(",", ""))
    return -value if match[1] or (match[3] or "").upper() == "DR" else value


def split_rows(text):
    rows, day, parts = [], None, []

    def amounts():
        return [m for part in parts for m in MONEY.finditer(part)]

    def close():
        found = amounts()
        if day and len(found) >= 2:
            description = " ".join(MONEY.sub(" ", " ".join(parts)).split())
            rows.append(Row(day, description, [to_money(m) for m in found]))

    text = SPLIT_YEARS.sub(r"\1 \4\2 \5\3\n", text)
    text = SPLIT_NUMBER.sub(r"\1\2\3", SPLIT_NAME.sub(r"\1 \2 \3", text))
    for line in text.splitlines():
        line = " ".join(line.split())
        start = ROW_START.match(line)
        found = to_date(start) if start else None
        if found:
            rest = line[start.end():]
            own = len(MONEY.findall(rest))
            # A date directly after the transaction date is the value date.
            if day and own < 2 and not any(parts):
                parts.append(rest)
                continue
            close()
            day, parts = found, [LEADING_DATE.sub("", rest).strip()]
        elif day:
            if FOOTER.match(line):
                close()
                day, parts = None, []
            elif line:
                parts.append(line)
    close()
    return rows


def check_balances(rows, opening):
    """Return [(row, type, amount, balance)] with type None when the balance does not prove the row."""
    result, previous = [], opening
    for position, row in enumerate(rows):
        proven = None
        for i, amount in enumerate(row.money):
            for balance in row.money[i + 1:]:
                if proven or not amount or previous is None:
                    continue
                if previous + abs(amount) == balance:
                    proven = ("CREDIT", abs(amount), balance)
                elif previous - abs(amount) == balance:
                    proven = ("DEBIT", abs(amount), balance)
        if proven is None and position == 0:
            # No earlier balance to compare with, so the bank's own wording must be clear.
            debit, credit = bool(DEBIT_WORDS.search(row.text)), bool(CREDIT_WORDS.search(row.text))
            values = [m for m in row.money if m]
            if debit != credit and len(values) >= 2:
                proven = ("DEBIT" if debit else "CREDIT", abs(values[0]), values[1])
        if proven is None:
            values = [m for m in row.money if m]
            previous = values[1] if len(values) > 1 else row.money[-1]
            result.append((row, None, None, None))
        else:
            previous = proven[2]
            result.append((row, *proven))
    return result


def describe(text):
    """Return (merchant, payment method, UPI ID, reference) from a statement description."""
    squeezed = re.sub(r"\s+", "", text)
    upper = text.upper()
    is_upi = re.search(r"\bUPI\b", upper) is not None
    reference = None
    if is_upi or re.search(r"\b(?:IMPS|NEFT|RTGS|MMT)\b", upper):
        found = set(re.findall(r"(?<!\d)\d{12}(?!\d)", squeezed))
        reference = found.pop() if len(found) == 1 else None
    # Next to a space it may be cut off by a narrow column, and half an ID could belong to someone else.
    ids = {m[1].lower() for m in UPI_ID.finditer(text)
           if not text[max(m.start() - 1, 0):m.start()].isspace() and not text[m.end():m.end() + 1].isspace()}
    upi_id = ids.pop() if len(ids) == 1 else None

    if is_upi:
        method = "UPI"
    elif re.search(r"\b(?:POS|ATM|ECOM|DEBIT CARD|OTHPOS|PURCH)\b", upper):
        method = "DEBIT_CARD"
    elif re.search(r"\b(?:NEFT|IMPS|RTGS|ACH|NACH|ECS|TRANSFER|TFR|INB|SIP)\b", upper):
        method = "BANK_TRANSFER"
    else:
        method = "OTHER"

    if re.search(r"\bATM\b.*\b(?:WDL|WITHDRAWAL|CASH)\b|\b(?:NWD|ATW)\b", upper):
        return "ATM WITHDRAWAL", method, None, reference
    name = None
    if is_upi or "/" in text:
        start = upper.find("UPI") if is_upi else 0
        for part in re.split(r"/|(?<=\w)-(?=\w)|\s-\s?|-$", text[start:]):
            part = " ".join(part.strip(" -*:.").split())
            if (part.upper() not in NOISE and "@" not in part and re.search(r"[A-Za-z]{2}", part)
                    and not re.search(r"\d{5,}", part) and not IFSC.fullmatch(part)):
                name = part
                break
    if name is None:
        name = " ".join(re.sub(r"[*/:]+|\b[A-Z]*\d{6,}[A-Z\d]*\b", " ", text).split()).strip(" -.")
        name = PREFIX.sub("", name).strip(" -.") or name
    return (name[:100] or "UNKNOWN MERCHANT"), method, upi_id, reference


def categorize(text, merchant, method, kind):
    if kind == "DEBIT" and BILL.search(text):
        return CARD_BILL
    if kind == "DEBIT" and FUND_PURCHASE.search(text):
        return "INVESTMENT_PURCHASE"
    return categorize_transaction(merchant, text, method, kind)


def parse_text(text):
    rows = split_rows(text)[:MAX_ROWS + 1]
    opening = OPENING.search(text)
    # Its groups are the groups of MONEY.
    opening = to_money(opening) if opening else None
    # Some banks print the newest transaction first.
    options = [check_balances(order, opening) for order in (rows, rows[::-1])]
    return max(options, key=lambda checked: sum(1 for item in checked if item[1]))


def parse_statement(versions):
    checked, text = max(((parse_text(v), v) for v in versions),
                        key=lambda item: sum(1 for row in item[0] if row[1]))
    if len(checked) > MAX_ROWS:
        return {"status": "TOO_LARGE"}
    proven = sum(1 for _, kind, _, _ in checked if kind)
    if any(CARD_STATEMENT.search(v) for v in versions) and (proven < 2 or proven * 2 < len(checked)):
        return parse_card_statement(versions)
    if not proven:
        return {"status": "NOT_RECOGNIZED"}
    accounts, bank = read_header(text)

    rows, unread, seen = [], [], Counter()
    for row, kind, amount, balance in checked:
        if kind is None:
            unread.append({"date": row.day.isoformat(), "description": row.text[:120]})
            continue
        # The balance makes this the same key when statements overlap or are uploaded again.
        identity = f"{row.day}|{kind}|{amount}|{balance}"
        seen[identity] += 1
        merchant, method, upi_id, reference = describe(row.text)
        rows.append({
            "key": hashlib.sha256(f"{identity}|{seen[identity]}".encode()).hexdigest(),
            "amount": str(amount), "merchant": merchant, "transactionDate": f"{row.day}T00:00:00+05:30",
            "transactionType": kind, "paymentMethod": method, "upiId": upi_id, "referenceNumber": reference,
            "category": categorize(row.text, merchant, method, kind),
        })
    days = [row.day for row, *_ in checked]
    return {"status": "READ", "type": "ACCOUNT", "verified": True, "bank": bank, "accountLast4": accounts.pop() if len(accounts) == 1 else None,
            "periodFrom": min(days).isoformat(), "periodTo": max(days).isoformat(), "rows": rows, "unread": unread}


def read_header(text):
    """Return (last four account digits, bank name)."""
    # Other people's bank codes appear in the rows, so look only above them.
    header = []
    for line in text[:6000].splitlines():
        if ROW_START.match(line.strip()) and (MONEY.search(line) or "/" in line[12:]):
            break
        header.append(line)
    header = "\n".join(header)
    accounts = {m[1][-4:] for m in ACCOUNT.finditer(header)}
    codes = [BANKS[c] for c in IFSC.findall(header) if c in BANKS]
    named = BANK_NAMES.search(header)
    names = {name.lower(): name for name in BANKS.values()} | {"state bank of india": "SBI"}
    bank = codes[0] if codes else names[named[0].lower()] if named else None
    return accounts, bank


def parse_card_statement(versions):
    options = [(*parse_card(v, DATE, to_date), v) for v in versions]
    rows, verified, text = max(options, key=lambda o: (o[1], len(o[0])))
    if not rows:
        return {"status": "CARD_STATEMENT"}
    if len(rows) > MAX_ROWS:
        return {"status": "TOO_LARGE"}
    named = BANK_NAMES.search(text)
    names = {name.lower(): name for name in BANKS.values()} | {"state bank of india": "SBI"}
    cards = {row[4] for row in rows}
    days = [row[0] for row in rows]
    return {"status": "READ", "type": "CARD", "verified": verified, "bank": names[named[0].lower()] if named else None,
            "accountLast4": cards.pop() if len(cards) == 1 else None,
            "periodFrom": min(days).isoformat(), "periodTo": max(days).isoformat(), "rows": card_rows(rows), "unread": []}


@router.post("/api/v1/extract/statement")
def extract_statement(request: StatementRequest):
    status, versions, opened = read_pages(request.pdf, request.all_passwords())
    result = parse_statement(versions) if status == "READ" else {"status": status}
    result["passwordIndex"] = opened
    logger.info("STATEMENT_PARSED: status=%s, rows=%s, unread=%s", result["status"],
                len(result.get("rows", [])), len(result.get("unread", [])))
    return result
