"""Writes the messages and statements that the Swift and Kotlin tests compare with the Python rules. Every name, number and reference is invented.

Run it after changing ai-service/sms_parser.py, statement_parser.py, card_statement_parser.py or the files they use, from this folder:
    ../ai-service/.venv/bin/python make-examples.py
Then change SmsReader and StatementReader in the same way, here (Swift) and in spenyo-android (Kotlin), until the tests of both apps pass.
"""
import json
import logging
import random
import sys
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "ai-service"))
logging.disable(logging.CRITICAL)

from fastapi import HTTPException  # noqa: E402
from rule_only_router import extract_sms_candidate  # noqa: E402
from sms_parser import SmsRequest  # noqa: E402
from statement_parser import parse_statement  # noqa: E402
from test_sms_parser import LAYOUTS  # noqa: E402

count = int(sys.argv[1]) if len(sys.argv) > 1 else 400
target = Path(sys.argv[2]) if len(sys.argv) > 2 else HERE / "FinPilotLocalTests" / "examples.json"
pick = random.Random(7)

NAMES = ["SHITALA", "CITY STORE", "Swiggy", "AMAZON", "RAHUL KUMAR", "rahul@okaxis", "VPA shop@ybl CITY STORE", "AMAZON PAY IN E COMMERCE", "UBER INDIA",
         "Ola Cabs", "CRED", "CRED Club", "DR. A SHAH", "M/S A&B TRADERS", "SBI MF", "NIPPON INDIA MF", "XXXX1234", "UNKNOWN", "12:30 CAFE", "KFC (kfc@ybl)", "D'MART",
         "Café Coffee", "रमेश", "BIGBASKET.COM", "A/c XX5678", "your own account", "INDIAN OIL-PUMP", "JIO*RECHARGE", "Apollo Pharmacy Ltd."]
DATES = ["10-12-26", "10/12/26", "10/12/2026", "10-Dec-26", "10Dec26", "10 Dec 2026", "10-DEC-2026", "2026-12-10", "09-12-26", "31-11-26", "10-12/26", "10-13-26", "1/2/26",
         "Dec 10, 2026", "December 10 2026", "10 December 2026", "10-12-126", "29-02-26", "10-12-36", "10-xyz-26", "0-12-26", "10Dec2026"]
TIMES = ["", "", "", " 14:22:10", " at 02:15 PM", " 12:05 am", ", 9:05", ":14:22:10", " 25:10", " 14:22 IST", " 13:10 PM", " 10:00 UTC", " 10:00 +05:30", " 11:61"]
AMOUNTS = ["60.00", "499", "1,499.00", "1,20,000.50", "12,34", "0.00", "75.5", "10,00,000", "1234567", "5.123", "99999999999999", "1,000,000"]
MONEY = ["Rs.", "Rs ", "INR ", "₹", "rs. ", "INR", "Rs"]
ACCOUNTS = ["A/C *1234", "A/c no. XX1234", "AC X1234", "Acct XX123", "account 1234", "a/c XX1234", "account ending 1234", "A/c"]
CARDS = ["HDFC Bank Card x1234", "ICICI Bank Card XX1234", "Axis Bank Credit Card no. XX1234", "SBI Debit Card ending 1234", "Card 1234"]
TAILS = ["", ". UPI Ref 634512345678", " Ref No 634512345678 -SBI", ". Avl Limit: INR 90,000", ". Not you? Call 18000000000", " (UPI 634512345678)", ". Bal Rs 5,000.00", ". IMPS Ref no. 634512345678.",
         ". If not u? call 1800000000. -SBI", " Refno 634512345678", "; ref AXIS12345678 and ref 634512345678", ". Never share your OTP"]
SHAPES = [
    "Sent {m}{a}\nFrom HDFC Bank {acc}\nTo {n}\nOn {d}{t}\nRef 634512345678{x}",
    "Sent {m}{a} from Kotak Bank {acc} to {n} on {d}{t}{x}",
    "{m}{a} spent on {card} at {n} on {d}{t}{x}",
    "{m}{a} spent using {card} on {d}{t} on {n}{x}",
    "Spent {m}{a}\n{card}\n{d}{t}\n{n}{x}",
    "ICICI Bank {acc} debited for {m}{a} on {d}{t}; {n} credited{x}",
    "Dear UPI user {acc} debited by {a} on date {d}{t} trf to {n}{x}",
    "Dear SBI User, your {acc}-credited by {m}{a} on {d}{t} transfer from {n}{x}",
    "{m}{a} debited\n{acc}\n{d}{t}\nUPI/P2M/634512345678/{n}{x}",
    "{m}{a} credited\n{acc}\n{d}{t}\nUPI/P2A/634512345678/{n}{x}",
    "Credit Alert! {m}{a} credited to HDFC Bank {acc} on {d}{t} from {n}{x}",
    "Your {acc} is credited with {m}{a} on {d}{t} from {n}{x}",
    "{m}{a} has been debited from your {acc} on {d}{t} to {n}{x}",
    "{m}{a} debited from {acc} for UPI payment to {n}{x}",
    "{m}{a} is credited to your {acc} by NEFT from {n} on {d}{t}{x}",
    "You have paid {m}{a} to {n} via UPI from {acc} on {d}{t}{x}",
    "You have received {m}{a} from {n} in {acc} on {d}{t}{x}",
    "{m}{a} received in your account {acc} from {n} on {d}{t}{x}",
    "{m}{a} transferred from your account {acc} to {n} date: {d}{t}{x}",
    "Payment of {m}{a} received on your HDFC Bank Credit Card XX1234 on {d}{t}{x}",
    "{m}{a} received towards your credit card XX1234 on {d}{t}. Payment successful{x}",
    "{m}{a} withdrawn from ATM using debit card XX1234 on {d}{t}{x}",
    "{m}{a} debited from {acc} towards your HDFC Bank Credit Card on {d}{t}{x}",
    "{m}{a} debited from {acc} on {d}{t} for SIP. Payee: {n}. UPI{x}",
    "{m}{a} credited to {acc} on {d}{t}. Remitter name: {n}. NEFT redemption{x}",
    "{m}{a} debited from {acc} on {d}{t}. Self transfer via UPI to {n}{x}",
    "{m}{a} debited from {acc} on {d}{t}. P2P transfer via IMPS. Info: {n}{x}",
    "{m}{a} paid to {n} from {acc} on {d}{t}{x}",
    "{m}{a} will be debited from {acc} on {d}{t} for {n}{x}",
    "Your payment of {m}{a} from {acc} to {n} failed on {d}{t}{x}",
    "{n} has requested {m}{a} from {acc} on {d}{t}{x}",
    "123456 is your OTP for {m}{a} at {n} on {card}{x}",
    "Total amount due {m}{a} on {card} by {d}{x}",
    "Get {m}{a} credited to your account instantly{x}",
]


def random_message():
    body = pick.choice(SHAPES).format(m=pick.choice(MONEY), a=pick.choice(AMOUNTS), acc=pick.choice(ACCOUNTS), card=pick.choice(CARDS), n=pick.choice(NAMES),
                                      d=pick.choice(DATES[:9] if pick.random() < .7 else DATES), t=pick.choice(TIMES), x=pick.choice(TAILS))
    if pick.random() < .15:
        words = body.split(" ")
        words.pop(pick.randrange(len(words)))
        body = " ".join(words)
    if pick.random() < .1:
        body = body.upper() if pick.random() < .5 else body.lower()
    if pick.random() < .05:
        body = body.replace(" ", "\u00a0 ", 2)
    return body


received = datetime.fromisoformat("2026-12-10T12:31:00+05:30")
examples = []
bodies = [layout[0] for layout in LAYOUTS.values()] + [random_message() for _ in range(count)]
for body in bodies:
    sender = pick.choice(["VM-HDFCBK", "VM-HDFCBK", None, "JD-SBIUPI", "+91 98765 43210"] if pick.random() < .1 else ["VM-HDFCBK"])
    millis = None if pick.random() < .25 else int(received.timestamp() * 1000)
    try:
        answer = extract_sms_candidate(SmsRequest(id="t", sender=sender, body=body, receivedAtEpochMillis=millis))
        data = answer["data"]
        expected = {
            "amount": data["amount"], "credit": data["transactionType"] == "CREDIT", "merchant": data["merchant"],
            "date": int((datetime.fromisoformat(data["transactionDate"]) - datetime(1970, 1, 1, tzinfo=timezone.utc)) / timedelta(seconds=1)),
            "timeSource": data["transactionTimeSource"].replace("EMAIL_RECEIVED", "MESSAGE_RECEIVED"), "method": data["paymentMethod"], "category": answer["category"],
            "upiId": data["upiId"], "reference": data["referenceNumber"], "last4": data["accountLast4"], "certain": answer["amountEvidenceStatus"] == "MATCHED",
        }
    except HTTPException:
        expected = None
    examples.append({"body": body, "sender": sender, "received": millis and millis // 1000, "expected": expected})

target.write_text(json.dumps(examples, ensure_ascii=False, indent=0) + "\n")
print(f"{len(examples)} messages, {sum(e['expected'] is not None for e in examples)} of them payments: {target}")


# Statements: the text of the PDF, as one or two versions.
pick = random.Random(11)
TEXTS = ["WDL TFR UPI/DR/{r}/{n}/SBIN/{u}@okaxis/Pay", "DEP TFR UPI/CR/{r}/{n}/HDFC/{u}@ybl/x", "TO TRANSFER-UPI/DR/{r}/{n}/SBIN/{u}@okaxis/Payment--", "UPI-{n}-{u}@ybl-YESB0000001-{r}-PAY",
         "BY TRANSFER-NEFT*HDFC0000001*N123456789*{n}--", "ATM WDL KOLKATA {r}", "TO TRANSFER-INB SBI CARDS CREDIT CARD PAYMENT--", "DEBIT-ACH DR INDIAN CLEARING CORP LTD--", "IMPS/{r}/{n}/x",
         "CREDIT INTEREST", "POS 123456XXXXXX1234 {n}", "{n}", "MMT/IMPS/{r}/{n}/self transfer", "CHQ 123456"]
CARD_TEXTS = ["{n}", "12345678901 {n} IN", "{n} 250", "{n} USD 12.50", "NETBANKING PAYMENT RECEIVED", "REFUND {n}", "AUTOPAY PAYMENT THANK YOU", "FEE ON CREDIT CARD PAYMENT", "{n} 11:42"]
FORMS = ["{d:%d/%m/%Y}", "{d:%d-%m-%y}", "{d:%d/%m/%y}", "{d.day} {d:%b} {d.year}", "{d:%d} {d:%b} {d.year}", "{d:%d}-{d:%b}-{d.year}", "{d.day} {d:%b}\n{d.year}", "{d:%d-%m-}\n{d:%y}", "{d.day}\n{d:%b}\n{d.year}"]
HEADERS = ["State Bank of India\nAccount Number : 00000031234561234\nIFS Code : SBIN0001234\n", "HDFC BANK\nAccount No : XXXXXX4321\n", "Statement\nA/c 1234567 and account 7654321\n", ""]


def rupees(value):
    whole, paise = f"{abs(value):.2f}".split(".")
    groups, whole = [whole[-3:]], whole[:-3]
    while whole:
        groups.insert(0, whole[-2:])
        whole = whole[:-2]
    return ",".join(groups) + "." + paise if pick.random() < .9 else f"{abs(value):.2f}"


def filled(text):
    name = pick.choice(NAMES[:9] + NAMES[13:])
    return text.format(r=f"6345{pick.randrange(10 ** 8):08d}", n=name, u="shop" + str(pick.randrange(9)))


def account_statement():
    balance, day, form, wide = Decimal(pick.randrange(-5000, 5000000)) / 100, date(2026, 1, 5), pick.choice(FORMS), pick.random() < .3
    opening = pick.choice(["Opening Balance {}", "Balance as on 1 Jan 2026 : {}", "BROUGHT FORWARD Rs.{}", ""]).format(("-" if balance < 0 else "") + rupees(balance))
    rows = []
    for _ in range(pick.randrange(1, 9)):
        day += timedelta(days=pick.randrange(3))
        amount, credit = Decimal(pick.randrange(1, 900000)) / 100, pick.random() < .4
        balance += amount if credit else -amount
        printed = form.format(d=day)
        text, end = filled(pick.choice(TEXTS)), rupees(balance) + (pick.choice([" Dr", "DR"]) if balance < 0 else pick.choice(["", "", " Cr"]))
        if wide and "\n" not in printed:
            short, year = f"{day.day} {day:%b}", day.year
            rows.append(f"{short}  {short}  {text}  {rupees(amount)}  {end}\n{year}  {year}  TRANSFER TO 4897690162094")
        elif pick.random() < .5:
            rows.append(f"{printed}\n{printed}\n{text}\n{rupees(amount)} {end}")
        else:
            rows.append(f"{printed}  {text[:30]}  {rupees(amount)}  {end}\n   {text[30:]}")
    if pick.random() < .3:
        rows.reverse()
    if pick.random() < .25:
        rows.pop(pick.randrange(len(rows)))
    if pick.random() < .2:
        rows.insert(pick.randrange(len(rows) + 1), pick.choice(["31/12/2099 LATER 1.00 2.00", "Page 1 of 2\nTxn Date  Value Date", "31/02/2026 NEVER 1.00 2.00", "Closing Balance 5.00"]))
    return pick.choice(HEADERS) + opening + "\nTxn Date  Value Date  Description  Debit  Credit  Balance\n" + "\n".join(rows) + "\n**This is a computer generated statement"


def card_statement():
    rows, debits, credits, day = [], Decimal(0), Decimal(0), date(2026, 1, 5)
    for _ in range(pick.randrange(1, 8)):
        day += timedelta(days=pick.randrange(4))
        amount, text = Decimal(pick.randrange(1, 900000)) / 100, filled(pick.choice(CARD_TEXTS))
        credit = "PAYMENT" in text or "REFUND" in text
        debits, credits = (debits, credits + amount) if credit else (debits + amount, credits)
        side = pick.choice(["", "", "", "Credit limit 50,000.00    "])
        rows.append(f"{side}{pick.choice(FORMS[:6]).format(d=day)}  {pick.choice(['', '10:15 '])}{text}{pick.choice(['  ', chr(10)])}{pick.choice(['', '₹', 'Rs. '])}{rupees(amount)}{pick.choice([' CR', ' Cr', 'CR']) if credit else pick.choice(['', '', ' DR'])}")
    if pick.random() < .2 and rows:
        rows.pop()
    points = pick.choice(["", "Reward Points\n"])
    return (pick.choice(["ICICI Bank Credit Card\n", "HDFC Bank\n", "SBI Card\n"]) + pick.choice(["Card 4315XXXXXXXX1002\n", "XXXX XXXX XXXX 9876\n", ""]) + "Total Amount Due "
            + rupees(max(debits - credits, Decimal(0))) + pick.choice([f"\nPurchases {rupees(debits)} Payments {rupees(credits)}\n", "\n"]) + points + "\n".join(rows) + "\nEMI offers\n")


statements = []
for number in range(max(count // 4, 1)):
    texts = [(card_statement if number % 3 == 0 else account_statement)() for _ in range(1 if pick.random() < .8 else 2)]
    answer = parse_statement(texts)
    expected = None if answer["status"] != "READ" else {
        "card": answer["type"] == "CARD", "verified": answer["verified"], "bank": answer["bank"], "last4": answer["accountLast4"], "from": answer["periodFrom"], "to": answer["periodTo"],
        "rows": [{"amount": r["amount"], "credit": r["transactionType"] == "CREDIT", "merchant": r["merchant"], "day": r["transactionDate"][:10], "method": r["paymentMethod"], "category": r["category"],
                  "upiId": r["upiId"], "reference": r["referenceNumber"], "last4": r.get("accountLast4", answer["accountLast4"])} for r in answer["rows"]],
        "unread": [{"day": r["date"], "text": r["description"]} for r in answer["unread"]],
    }
    statements.append({"texts": texts, "status": answer["status"], "expected": expected})
target = target.with_name("statements.json")
target.write_text(json.dumps(statements, ensure_ascii=False, indent=0) + "\n")
print(f"{len(statements)} statements, {sum(e['expected'] is not None for e in statements)} of them readable: {target}")
