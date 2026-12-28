"""Bank SMS extraction. Local rules only; the message is never stored or logged.

Known layouts are tried first. Anything else goes through the same conservative
engine as email. Unknown or ambiguous messages are rejected, never guessed.
"""
import re
from datetime import datetime, timedelta, timezone

from pydantic import BaseModel, Field

from evidence_validator import verify_amount_evidence
from payment_identifiers import extract_identifiers
from schemas import EmailRequest, TransactionResponse
from transaction_parser import (
    BAD_BODY, DATE_FORMATS, IST, UNKNOWN, clean_name, extract_transaction,
    parse_amount, parse_clock, reject, time_for_day,
)

FLAGS = re.IGNORECASE


class SmsRequest(BaseModel):
    id: str = Field(min_length=1, max_length=255)
    sender: str | None = Field(default=None, max_length=64)
    body: str = Field(min_length=1, max_length=2000)
    receivedAtEpochMillis: int | None = Field(default=None, gt=0)


NOT_A_TRANSACTION = re.compile(
    r"\b(?:otp|one[\s-]time password|verification code)\s*(?:is|:|for|to)\b|"
    r"\bis\s+(?:your|the)\s+(?:\w+\s+){0,3}(?:otp|one[\s-]time password|code)\b|"
    r"\b(?:has\s+)?request(?:ed|ing)\s+(?:money|payment|rs|inr|₹)|\bcollect request\b|"
    r"\b(?:failed|declined|unsuccessful)\b|"
    r"\b(?:payment|amount|bill|emi|minimum|total)\s+(?:amount\s+)?(?:is\s+)?due\b|\bdue (?:on|date|by)\b|"
    r"\bpre-?approved\b|\bapply now\b|\bcongratulations\b",
    FLAGS,
)
PHONE_NUMBER = re.compile(r"\+?\d{10,13}")

RUPEES = r"(?:INR|Rs\.?|₹)\s*"
AMT = r"(?P<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]*\d)"
MASK = r"(?:no\.?\s*)?(?:ending\s+)?[x*]*\s?\d{3,6}"
ACCT = r"(?:a/c|ac|acct|account)\.?\s*" + MASK
WHEN = (
    r"(?P<date>\d{4}-\d{2}-\d{2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{1,2}[- ]?[A-Za-z]{3}[- ]?\d{2,4})"
    r"(?:[\s,:]+(?:at\s+)?(?P<time>\d{1,2}:\d{2}(?::\d{2})?(?:\s?[AP]M)?))?(?:\s*IST)?"
)
WHO = r"(?P<merchant>.{1,120}?)"
STOP = r"(?=\s*(?:\.\s|\.?$|\(|;|,|\bref|\bUPI\b|\bavl|\bavail|\bnot you|\bif not|\bcall\b|\bsms\b|-SBI))"


def _t(name, direction, method, pattern):
    return name, direction, method, re.compile(pattern, FLAGS)


# Layouts are based on commonly seen formats. Add a synthetic example to
# test_sms_parser.py whenever a real message needs a new or changed layout.
TEMPLATES = (
    _t("SENT_FROM_TO", "DEBIT", "UPI",
       rf"\bsent\s+{RUPEES}{AMT}\s+from\s+.{{2,40}}?{ACCT}\s+to\s+{WHO}\s+on\s+{WHEN}"),
    _t("CARD_AT_ON", "DEBIT", "CARD",
       rf"{RUPEES}{AMT}\s+spent\s+(?:on|using|via|from)\s+.{{0,40}}?card\s*{MASK}\s+at\s+{WHO}\s+on\s+{WHEN}"),
    _t("CARD_ON_AT", "DEBIT", "CARD",
       rf"{RUPEES}{AMT}\s+spent\s+(?:on|using|via|from)\s+.{{0,40}}?card\s*{MASK}\s+on\s+{WHEN}\s+(?:at|on)\s+{WHO}{STOP}"),
    _t("CARD_LINES", "DEBIT", "CARD",
       rf"\bspent\s+{RUPEES}{AMT}\s+.{{0,30}}?card\s*{MASK}\s+{WHEN}\s+{WHO}{STOP}"),
    _t("DEBITED_X_CREDITED", "DEBIT", "UPI",
       rf"\b{ACCT}\s+(?:is\s+)?debited\s+(?:for|with)\s+{RUPEES}{AMT}\s+on\s+{WHEN}\s*[;,&]\s*(?:and\s+)?{WHO}\s+credited\b"),
    _t("DEBITED_BY_TRF", "DEBIT", "UPI",
       rf"\b{ACCT}[\s-]*debited\s+by\s+(?:{RUPEES})?{AMT}\s+on\s+(?:date\s+)?{WHEN}\s+(?:trf|transfer(?:red)?)\s+to\s+{WHO}{STOP}"),
    _t("CREDITED_BY_TRF", "CREDIT", "UPI",
       rf"\b{ACCT}[\s-]*credited\s+by\s+(?:{RUPEES})?{AMT}\s+on\s+(?:date\s+)?{WHEN}\s+(?:trf|transfer(?:red)?)\s+from\s+{WHO}{STOP}"),
    _t("UPI_SLASH_DEBIT", "DEBIT", "UPI",
       rf"{RUPEES}{AMT}\s+debited\s+(?:from\s+)?{ACCT}\s+{WHEN}\s+UPI/P2[AM]/\d+/{WHO}{STOP}"),
    _t("UPI_SLASH_CREDIT", "CREDIT", "UPI",
       rf"{RUPEES}{AMT}\s+credited\s+(?:to\s+)?{ACCT}\s+{WHEN}\s+UPI/P2[AM]/\d+/{WHO}{STOP}"),
    _t("CREDITED_TO_FROM", "CREDIT", "UPI",
       rf"{RUPEES}{AMT}\s+credited\s+to\s+.{{0,40}}?{ACCT}\s+on\s+{WHEN}\s+(?:from|by)\s+(?:VPA\s+)?{WHO}{STOP}"),
    _t("CREDITED_WITH_FROM", "CREDIT", "UPI",
       rf"\b{ACCT}\s+is\s+credited\s+with\s+{RUPEES}{AMT}\s+on\s+{WHEN}\s+from\s+{WHO}{STOP}"),
)


def _payment_method(method, text):
    if method == "UPI" and not re.search(r"\bupi\b|@", text, FLAGS) and re.search(
            r"\b(?:NEFT|IMPS|RTGS)\b", text, FLAGS):
        return "BANK_TRANSFER"
    if method != "CARD":
        return method
    if re.search(r"\bdebit\s+card\b", text, FLAGS):
        return "DEBIT_CARD"
    # Only credit cards report a remaining limit.
    if re.search(r"\bcredit\s+card\b|\b(?:avl|available|avail)\.?\s*(?:cr(?:edit)?\s*)?(?:limit|lmt)\b", text, FLAGS):
        return "CREDIT_CARD"
    return "CARD"


def _day(value):
    for fmt in DATE_FORMATS:
        try:
            return datetime.strptime(value, fmt).date()
        except ValueError:
            continue
    return None


def _from_template(sms, text):
    found = {}
    for name, direction, method, pattern in TEMPLATES:
        for match in pattern.finditer(text):
            found.setdefault(match.span("amount"), (direction, method, match))
    if not found:
        return None, False
    if len(found) > 1:
        return reject("SMS_AMBIGUOUS"), True
    direction, method, match = next(iter(found.values()))
    day = _day(match["date"])
    if day is None:
        return reject("SMS_DATE_INVALID"), True
    if match["time"]:
        clock = parse_clock(match["time"])
        if clock is None:
            return reject("SMS_TIME_INVALID"), True
        when, source = datetime.combine(day, clock, tzinfo=IST), "BANK_REPORTED"
    else:
        when, source = time_for_day(day, sms.receivedAtEpochMillis)
    return TransactionResponse(
        sourceMessageId=sms.id, amount=parse_amount(match["amount"]), currency="INR",
        merchant=clean_name(match["merchant"]) or UNKNOWN, transactionDate=when,
        transactionType=direction, paymentMethod=_payment_method(method, text),
        source="SMS", transactionTimeSource=source, **extract_identifiers(text),
    ), True


def extract_sms(sms: SmsRequest):
    """Return (transaction, amount evidence) or (None, None)."""
    text = " ".join(sms.body.split())
    if sms.sender and PHONE_NUMBER.fullmatch(re.sub(r"[\s-]", "", sms.sender)):
        # Banks use registered sender names, never an ordinary phone number.
        return reject("SMS_PERSONAL_SENDER"), None
    if NOT_A_TRANSACTION.search(text) or BAD_BODY.search(text):
        return reject("SMS_NOT_A_TRANSACTION"), None
    try:
        transaction, recognised = _from_template(sms, text)
    except ValueError:
        return reject("SMS_INVALID_VALUE"), None
    if recognised:
        evidence = "MATCHED"  # The layout itself fixes which number is the amount.
    else:
        # Without a masked account or card it may be an advertisement.
        if extract_identifiers(text)["accountLast4"] is None:
            return reject("SMS_NO_ACCOUNT"), None
        transaction = extract_transaction(EmailRequest(
            id=sms.id, sender="sms@sms.invalid", subject="SMS", date="SMS", body=text,
            receivedAtEpochMillis=sms.receivedAtEpochMillis,
        ), use_received_date=True)
        evidence = None
        if transaction is not None:
            transaction = transaction.model_copy(update={"source": "SMS"})
            evidence = verify_amount_evidence(text, transaction.amount)
    if transaction is None:
        return None, None
    if transaction.transactionDate > datetime.now(timezone.utc) + timedelta(days=1):
        return reject("SMS_FUTURE_DATE"), None
    return transaction, evidence
