import logging
import re

from datetime import datetime, time, timedelta, timezone
from decimal import Decimal, InvalidOperation
from email.utils import parseaddr
from zoneinfo import ZoneInfo

from payment_identifiers import extract_identifiers
from schemas import EmailRequest, TransactionResponse


IST = ZoneInfo("Asia/Kolkata")
FLAGS = re.IGNORECASE
logger = logging.getLogger("uvicorn.error")


AMOUNT = (
    r"(?:INR\b|Rs\.?\s*|₹)\s*"
    r"(?P<amount>\d[\d,]*(?:\.\d{1,2})?)"
    r"(?![\d,]|\.\d)"
)

ACTION = (
    r"(?P<action>debited|credited|spent|paid|"
    r"received|withdrawn|transferred)"
)

EVENT_PATTERNS = (
    re.compile(
        AMOUNT
        + r"\s+(?:(?:has been|was|is)\s+)?"
        + ACTION
        + r"\b",
        FLAGS
    ),
    re.compile(
        ACTION
        + r"\s+(?:(?:by|with|for|of|amount of)\s+)?"
        + AMOUNT,
        FLAGS
    ),
)

BAD_SUBJECT = re.compile(
    r"\b(?:otp|one.time password|verification code|"
    r"failed|declined|unsuccessful|pending|"
    r"payment request|payment due|bill due|statement|"
    r"reminder|offer|advertisement|invoice|scheduled)\b",
    FLAGS
)

BAD_BODY = re.compile(
    r"\b(?:transaction|payment|transfer)\s+"
    r"(?:(?:has|was|is)\s+)?(?:been\s+)?"
    r"(?:failed|declined|unsuccessful|pending)\b|"
    r"\b(?:will be|to be)\s+(?:debited|credited)\b|"
    r"\byour (?:otp|one.time password)\s+is\b",
    FLAGS
)

ICICI = re.compile(
    r"has been used for a transaction of INR\s+"
    r"(?P<amount>[\d,]+(?:\.\d{1,2})?)\s+"
    r"on\s+(?P<date>[A-Za-z]{3}\s+\d{1,2},\s+\d{4})"
    r"\s+at\s+(?P<time>\d{2}:\d{2}:\d{2})\."
    r"\s+Info:\s+(?P<merchant>.+?)\.(?=\s|$)",
    FLAGS
)

# Axis Bank's itemized card-alert format (labels rather than action sentences).
AXIS_SUBJECT = re.compile(
    r"^" + AMOUNT + r"\s+spent on credit card no\.?\s*(?P<card>(?:X{2,}|\*{2,})\d{4})$",
    FLAGS
)
AXIS_CARD = re.compile(
    r"\bTransaction Amount\s*:\s*" + AMOUNT
    + r"\s+Merchant Name\s*:\s*(?P<merchant>.{1,255}?)"
    + r"\s+Axis Bank Credit Card No\.?\s*:?\s*(?P<card>(?:X{2,}|\*{2,})\d{4})"
    + r"\s+Date\s*&\s*Time\s*:\s*(?P<date>\d{2}[-/]\d{2}[-/]\d{4})"
    + r"\s*,?\s*(?P<time>\d{2}:\d{2}:\d{2})\s+IST\b",
    FLAGS
)
AXIS_SUMMARY = re.compile(r"\bsummary of your Axis Bank Credit Card Transaction\b", FLAGS)


DATE = (
    r"(?:\d{4}-\d{1,2}-\d{1,2}|"
    r"\d{1,2}[-/]\d{1,2}[-/](?:\d{4}|\d{2})|"
    r"[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}|"
    r"\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4}|"
    r"\d{1,2}[- ]?[A-Za-z]{3}[- ]?(?:\d{4}|\d{2}))"
)

DATE_PATTERN = re.compile(
    r"\b(?:on\s+|(?:transaction\s+)?date\s*:\s*)"
    r"(?P<date>" + DATE + r")(?![\w/-])"
    r"(?:\s+(?:(?:at\s+)|(?:time\s*:\s*))?"
    r"(?P<time>\d{1,2}:\d{2}(?::\d{2})?"
    r"(?:\s*[AP]M)?)"
    r"(?:\s*(?P<zone>IST|UTC|GMT|Z|"
    r"[+-]\d{2}:?\d{2}))?)?",
    FLAGS
)

DATE_FORMATS = (
    "%Y-%m-%d",
    "%d-%m-%Y",
    "%d/%m/%Y",
    "%d-%m-%y",
    "%d/%m/%y",
    "%b %d, %Y",
    "%B %d, %Y",
    "%b %d %Y",
    "%B %d %Y",
    "%d %b %Y",
    "%d %B %Y",
    "%d-%b-%Y",
    "%d-%b-%y",
    "%d %b %y",
    "%d%b%Y",
    "%d%b%y",
)

INSTRUMENT = re.compile(
    r"\b(?:UPI|NEFT|IMPS|RTGS|bank account|"
    r"account|a/c|credit card|debit card|"
    r"card ending|card no|ATM)\b",
    FLAGS
)

UNKNOWN = "UNKNOWN MERCHANT"

NAME_END = (
    r"(?=\s+(?:on|at|via|using|through|"
    r"ref(?:erence)?|txn|utr|date|time|"
    r"available balance|balance|"
    r"UPI (?:ID|transaction)|VPA|"
    r"merchant\s*(?:name|:)|"
    r"payee\s*(?:name|:)|"
    r"beneficiary\s*(?:name|:)|"
    r"recipient\s*(?:name|:)|"
    r"remitter\s*(?:name|:)|"
    r"sender\s*(?:name|:)|"
    r"important note|if you)\b|"
    r"[;|]|\.(?:\s|$)|$)"
)


# 1. Diagnostic logging

def reject(reason: str):

    logger.info("PARSER_REJECTED: reason=%s", reason)

    return None


# 2. Validate amount

def parse_amount(value: str) -> Decimal:

    if not re.fullmatch(
        r"(?:\d+|\d{1,3}(?:,\d{3})+|"
        r"\d{1,2}(?:,\d{2})*,\d{3})"
        r"(?:\.\d{1,2})?",
        value
    ):
        raise ValueError("Invalid amount")

    amount = Decimal(value.replace(",", ""))

    if (
        not amount.is_finite()
        or not 0 < amount < Decimal("10000000000000")
    ):
        raise ValueError("Unsupported amount")

    return amount


# 3. Identify payment method

def payment_method(body: str) -> str:

    patterns = (
        (r"\b(?:UPI|VPA)\b", "UPI"),
        (
            r"\b(?:NEFT|IMPS|RTGS|bank transfer)\b",
            "BANK_TRANSFER"
        ),
        (r"\bcredit\s+card\b", "CREDIT_CARD"),
        (r"\b(?:debit\s+card|ATM)\b", "DEBIT_CARD"),
    )

    for pattern, method in patterns:

        if re.search(pattern, body, FLAGS):
            return method

    return "OTHER"


# 4. Extract transaction date and time

def received_time(received_at_ms: int | None) -> datetime | None:

    if received_at_ms is None:
        return None

    try:
        return (
            datetime(1970, 1, 1, tzinfo=timezone.utc)
            + timedelta(milliseconds=received_at_ms)
        ).astimezone(IST)

    except (ValueError, OverflowError):
        return None


def time_for_day(day, received_at_ms: int | None) -> tuple[datetime, str]:
    """The alert has a date but no time. Use the arrival time only if it
    arrived on that same date; never invent an exact time."""

    received = received_time(received_at_ms)

    if received is not None and received.date() == day:
        return received, "EMAIL_RECEIVED"

    return datetime.combine(day, time.min, tzinfo=IST), "DATE_ONLY"


def parse_clock(value: str) -> time | None:

    clock = re.sub(r"\s*([AP]M)$", r" \1", value.upper()).strip()

    for fmt in ("%I:%M:%S %p", "%I:%M %p", "%H:%M:%S", "%H:%M"):

        try:
            return datetime.strptime(clock, fmt).time()

        except ValueError:
            pass

    return None


def transaction_time(
    text: str,
    received_at_ms: int | None = None
) -> tuple[datetime, str] | None:

    match = DATE_PATTERN.search(text)

    if match is None:
        return None

    day = None

    for fmt in DATE_FORMATS:

        try:

            day = datetime.strptime(
                match["date"],
                fmt
            ).date()

            break

        except ValueError:
            pass

    if day is None:
        return None


    # No transaction time provided by the bank.

    if match["time"] is None:

        return time_for_day(day, received_at_ms)


    # Actual transaction time is available.

    zone = (match["zone"] or "IST").upper()

    try:

        tz = IST if zone == "IST" else (
            ZoneInfo("UTC")
            if zone in ("UTC", "GMT", "Z")
            else datetime.strptime(zone, "%z").tzinfo
        )

    except ValueError:
        return None

    parsed = parse_clock(match["time"])

    if parsed is None:
        return None

    return datetime.combine(day, parsed, tzinfo=tz), "BANK_REPORTED"


# 5. Validate merchant name

def clean_name(value: str) -> str | None:

    name = value.strip(" .,:;-")

    name = re.sub(
        r"\s*\([^()]*@[^()]*\)\s*$",
        "",
        name
    ).strip()

    if (
        not name
        or len(name) > 255
        or "@" in name
        or re.search(
            r"\*{2,}|\bX{3,}\w*\b",
            name,
            FLAGS
        )
        or not re.search(r"[A-Za-z]", name)
        or re.match(
            r"(?:your\b|a/c\b|account\b|"
            r"card\b|bank account\b|VPA\b|"
            r"UPI\b|XX+\d|\d{1,2}:\d{2})",
            name,
            FLAGS
        )
        or name.upper() in {
            "UNKNOWN",
            "UNKNOWN MERCHANT",
            "NA",
            "N/A"
        }
    ):
        return None

    return name


# 6. Extract merchant or counterparty

def counterparty(text: str, direction: str) -> str:

    if direction == "CREDIT":

        name_labels = (
            r"(?:remitter|sender|payer)"
            r"(?:\s+name)?\s*:"
        )

        other_labels = (
            r"(?:received\s+from|credited\s+from)"
        )

        link = r"from"

    else:

        name_labels = (
            r"(?:merchant|payee|beneficiary|recipient)"
            r"(?:\s+name)?\s*:"
        )

        other_labels = r"(?:info\s*:|paid\s+to)"

        link = r"(?:to|at)"

    for labels in (name_labels, other_labels):

        matches = list(
            re.finditer(
                r"\b" + labels + r"\s*(.+?)" + NAME_END,
                text,
                FLAGS
            )
        )

        if matches:

            names = {
                name
                for match in matches
                if (name := clean_name(match[1]))
            }

            if len(names) == 1:

                return names.pop()

            return UNKNOWN

    for match in re.finditer(
        r"\b" + link + r"\s+(.+?)" + NAME_END,
        text,
        FLAGS
    ):

        candidate = match[1]

        # "to VPA shop@bank SHOP NAME": the name follows the UPI ID.
        name = clean_name(
            re.sub(r"^(?:VPA\s+)?\S+@\S+\s+", "", candidate)
        )

        if name:
            return name

        if "@" in candidate or "*" in candidate:

            return UNKNOWN

    return UNKNOWN


# 7. Construct normalized transaction

def make_transaction(
    email,
    amount,
    date,
    merchant,
    direction,
    method,
    time_source
):

    if merchant == UNKNOWN:

        logger.info("PARSER_MERCHANT_UNKNOWN")

    logger.info(
        "PARSER_TRANSACTION_TIME_SOURCE: source=%s",
        time_source
    )

    return TransactionResponse(

        sourceMessageId=email.id,

        amount=amount,

        currency="INR",

        merchant=merchant,

        transactionDate=date,

        transactionType=direction,

        paymentMethod=method,

        source="GMAIL",

        transactionTimeSource=time_source,

        **extract_identifiers(email.body)
    )


# 8. Main extraction engine

def extract_transaction(
    email: EmailRequest,
    use_received_date: bool = False
) -> TransactionResponse | None:

    body = re.sub(
        r"\s+",
        " ",
        email.body
    ).strip()

    sender = parseaddr(email.sender)[1].lower()

    if "@" not in sender:
        return reject("INVALID_SENDER")

    if BAD_SUBJECT.search(email.subject):
        return reject("EXCLUDED_SUBJECT")

    if BAD_BODY.search(body):
        return reject("EXCLUDED_BODY")

    try:

        # A specific labeled Axis credit-card-alert template. The subject and
        # transaction block must agree; never use the available credit limit.
        if sender == "alerts@axis.bank.in" and (
            AXIS_SUMMARY.search(body) or AXIS_SUBJECT.fullmatch(email.subject.strip())
        ):
            subject = AXIS_SUBJECT.fullmatch(email.subject.strip())
            rows = list(AXIS_CARD.finditer(body))
            if not subject or not AXIS_SUMMARY.search(body) or len(rows) != 1:
                return reject("AXIS_CARD_FORMAT_UNSUPPORTED")
            if len(re.findall(r"\bTransaction Amount\s*:", body, FLAGS)) != 1:
                return reject("AXIS_CARD_AMBIGUOUS")
            row = rows[0]
            amount = parse_amount(row["amount"])
            if amount != parse_amount(subject["amount"]) or row["card"][-4:] != subject["card"][-4:]:
                return reject("AXIS_CARD_SUBJECT_MISMATCH")
            date = datetime.strptime(
                row["date"].replace("/", "-") + " " + row["time"],
                "%d-%m-%Y %H:%M:%S"
            ).replace(tzinfo=IST)
            merchant = clean_name(row["merchant"])
            if merchant is None:
                return reject("AXIS_CARD_MERCHANT_MISSING")
            return make_transaction(email, amount, date, merchant, "DEBIT", "CREDIT_CARD", "BANK_REPORTED")

        # Existing ICICI format with actual transaction time.

        if (
            sender == "credit_cards@icici.bank.in"
            and "transaction alert" in email.subject.lower()
        ):

            match = ICICI.search(body)

            if match:

                date = datetime.strptime(
                    f"{match['date']} {match['time']}",
                    "%b %d, %Y %H:%M:%S"
                ).replace(tzinfo=IST)

                return make_transaction(
                    email,
                    parse_amount(match["amount"]),
                    date,
                    clean_name(match["merchant"]) or UNKNOWN,
                    "DEBIT",
                    "CREDIT_CARD",
                    "BANK_REPORTED"
                )


        # Generic multi-bank extraction.

        matches = sorted(
            (
                match
                for pattern in EVENT_PATTERNS
                for match in pattern.finditer(body)
            ),
            key=lambda match: match.start()
        )

        if not matches:

            return reject("NO_AMOUNT_ACTION_MATCH")

        if len(matches) != 1:

            return reject("AMBIGUOUS_TRANSACTION")

        match = matches[0]

        action = match["action"].lower()

        context = body[
            max(0, match.start() - 100):
            match.end() + 240
        ]

        if not INSTRUMENT.search(context):

            return reject("NO_PAYMENT_CONTEXT")


        # Determine transaction direction.

        if action in ("paid", "received", "transferred"):

            before = body[
                max(0, match.start() - 30):
                match.start()
            ]

            after = body[
                match.end():
                match.end() + 80
            ]

            you = bool(
                re.search(
                    r"\byou\s+(?:have\s+)?$",
                    before,
                    FLAGS
                )
            )

            incoming = bool(
                re.match(
                    r"\s+(?:in|into|to)\s+your\s+"
                    r"(?:bank\s+)?account\b",
                    after,
                    FLAGS
                )
            ) or (
                # A bill payment that the card issuer has received.
                action == "received"
                and not you
                and bool(
                    re.match(
                        r"\s+(?:on|to|towards|for|against)\s+your\s+"
                        r"(?:\w+\s+){0,3}credit\s+card\b",
                        after,
                        FLAGS
                    )
                )
            )

            outgoing = bool(
                re.match(
                    r"\s+from\s+your\s+"
                    r"(?:bank\s+)?account\b",
                    after,
                    FLAGS
                )
            )

            if incoming:

                if you and action in ("paid", "transferred"):

                    return reject("AMBIGUOUS_DIRECTION")

                direction = "CREDIT"

            elif outgoing:

                if action == "received":

                    return reject("AMBIGUOUS_DIRECTION")

                direction = "DEBIT"

            elif you:

                direction = (
                    "CREDIT"
                    if action == "received"
                    else "DEBIT"
                )

            else:

                return reject("AMBIGUOUS_DIRECTION")

        else:

            direction = (
                "CREDIT"
                if action == "credited"
                else "DEBIT"
            )


        # Extract transaction date and resolve its time.

        remaining = body[
            match.end():
            match.end() + 240
        ]

        date_result = transaction_time(
            remaining,
            email.receivedAtEpochMillis
        )

        if date_result is None and use_received_date:

            received = received_time(email.receivedAtEpochMillis)

            if received is not None:
                date_result = received, "EMAIL_RECEIVED"

        if date_result is None:

            return reject("TRANSACTION_DATE_NOT_FOUND")

        date, time_source = date_result

        merchant = counterparty(
            remaining,
            direction
        )

        return make_transaction(
            email,
            parse_amount(match["amount"]),
            date,
            merchant,
            direction,
            payment_method(context),
            time_source
        )

    except (ValueError, InvalidOperation):

        return reject("INVALID_TRANSACTION_VALUE")
