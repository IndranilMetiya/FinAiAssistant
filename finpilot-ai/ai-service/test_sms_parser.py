"""Synthetic messages only. Names, account digits and references are invented."""
import unittest
from datetime import datetime

from fastapi import HTTPException

from payment_identifiers import extract_identifiers
from rule_only_router import extract_rule_candidate, extract_sms_candidate
from schemas import EmailRequest
from sms_parser import SmsRequest
from transaction_categorizer import categorize_transaction

RECEIVED = int(datetime.fromisoformat("2026-12-10T12:31:00+05:30").timestamp() * 1000)
REF = "634512345678"


def sms(body, sender="VM-HDFCBK", received=RECEIVED):
    return extract_sms_candidate(SmsRequest(id="t1", sender=sender, body=body, receivedAtEpochMillis=received))


def email(body, subject="Transaction alert"):
    return extract_rule_candidate(EmailRequest(id="e1", sender="alerts@bank.example", subject=subject,
                                               date="x", body=body, receivedAtEpochMillis=RECEIVED))


# body, amount, type, method, merchant, account digits, reference
LAYOUTS = {
    "sent": (f"Sent Rs.60.00\nFrom HDFC Bank A/C *1234\nTo SHITALA\nOn 10/12/26\nRef {REF}\nNot You?\nCall 18000000000/SMS BLOCK UPI to 7300000000",
             "60.00", "DEBIT", "UPI", "SHITALA", "1234", REF),
    "sent_vpa": (f"Sent Rs.60.00 from Kotak Bank AC X1234 to shitala@okaxis on 10-12-26.UPI Ref {REF}. Not you, visit example",
                 "60.00", "DEBIT", "UPI", "UNKNOWN MERCHANT", "1234", REF),
    "card_at_on": ("Rs.499.00 spent on HDFC Bank Card x1234 at AMAZON on 2026-12-10:14:22:10.Not you?",
                   "499.00", "DEBIT", "CARD", "AMAZON", "1234", None),
    "card_on_at": ("INR 1,499.00 spent using ICICI Bank Card XX1234 on 10-Dec-26 on AMAZON. Avl Limit: INR 1,20,000.00. Not you?",
                   "1499.00", "DEBIT", "CREDIT_CARD", "AMAZON", "1234", None),
    "card_lines": ("Spent INR 499\nAxis Bank Card no. XX1234\n10-12-26 14:22:10 IST\nAMAZON\nAvl Limit: INR 90000\nNot you?",
                   "499", "DEBIT", "CREDIT_CARD", "AMAZON", "1234", None),
    "x_credited": (f"ICICI Bank Acct XX123 debited for Rs 240.00 on 10-Dec-26; SHITALA credited. UPI:{REF}. Call 18000000 for dispute.",
                   "240.00", "DEBIT", "UPI", "SHITALA", "123", REF),
    "sbi_debit": (f"Dear UPI user A/C X1234 debited by 60.0 on date 10Dec26 trf to SHITALA Refno {REF}. If not u? call 1800000000. -SBI",
                  "60.0", "DEBIT", "UPI", "SHITALA", "1234", REF),
    "sbi_credit": (f"Dear SBI User, your A/c X1234-credited by Rs.500 on 10Dec26 transfer from RAHUL Ref No {REF} -SBI",
                   "500", "CREDIT", "UPI", "RAHUL", "1234", REF),
    "axis_upi": (f"INR 60.00 debited\nA/c no. XX1234\n10-12-26, 12:30:45\nUPI/P2M/{REF}/SHITALA\nNot you? SMS BLOCKUPI",
                 "60.00", "DEBIT", "UPI", "SHITALA", "1234", REF),
    "credited_vpa": (f"Credit Alert!\nRs.5000.00 credited to HDFC Bank A/c XX1234 on 10-12-26 from VPA rahul@okaxis (UPI {REF})",
                     "5000.00", "CREDIT", "UPI", "UNKNOWN MERCHANT", "1234", REF),
    "generic": (f"Rs.750.00 debited from your account XX1234 on 10-12-2026 to CITY STORE. UPI Ref {REF}",
                "750.00", "DEBIT", "UPI", "CITY STORE", "1234", REF),
}


class SmsTests(unittest.TestCase):
    def test_layouts(self):
        for name, (body, amount, kind, method, merchant, account, ref) in LAYOUTS.items():
            with self.subTest(name):
                r = sms(body)
                d = r["data"]
                self.assertEqual((d["amount"], d["transactionType"], d["paymentMethod"], d["merchant"],
                                  d["accountLast4"], d["referenceNumber"], d["source"]),
                                 (amount, kind, method, merchant, account, ref, "SMS"))
                self.assertTrue(d["transactionDate"].startswith("2026-12-10"))
                self.assertEqual(r["amountEvidenceStatus"], "MATCHED")

    def test_time_source(self):
        self.assertEqual(sms(LAYOUTS["axis_upi"][0])["data"]["transactionTimeSource"], "BANK_REPORTED")
        self.assertEqual(sms(LAYOUTS["sent"][0])["data"]["transactionTimeSource"], "EMAIL_RECEIVED")
        self.assertEqual(sms(LAYOUTS["sent"][0], received=None)["data"]["transactionTimeSource"], "DATE_ONLY")

    def test_no_date_uses_arrival(self):
        d = sms("Rs.75.00 debited from A/c XX1234 for UPI payment to CITY STORE")["data"]
        self.assertEqual(d["transactionTimeSource"], "EMAIL_RECEIVED")

    def test_rejected(self):
        for body in (
            "123456 is your OTP for a transaction of Rs.500.00 on card XX1234. Do not share.",
            "OTP is 123456 for Rs 500 debited from A/c XX1234",
            "Rs.500 will be debited from A/c XX1234 on 12-12-26 for NETFLIX",
            "Your UPI transaction of Rs.60.00 from A/c XX1234 failed on 10-12-26",
            "RAHUL has requested Rs.500 from you. Approve on 10-12-26 from A/c XX1234",
            "Your credit card XX1234 total amount due Rs.5000 due on 12-12-26",
            "Get Rs.500 credited to your account instantly! Visit example",
            "Hey, I paid Rs.500 to the plumber today",
            LAYOUTS["sent"][0] + " " + LAYOUTS["sent"][0],
            "Rs.60.00 debited from A/c XX1234 on 10-12-36 to CITY STORE",
        ):
            with self.subTest(body[:40]), self.assertRaises(HTTPException) as ctx:
                sms(body)
            self.assertEqual(ctx.exception.status_code, 422)

    def test_phone_number_sender_rejected(self):
        with self.assertRaises(HTTPException):
            sms(LAYOUTS["sent"][0], sender="+91 98765 43210")


class IdentifierTests(unittest.TestCase):
    def test_email_address_is_not_upi(self):
        self.assertIsNone(extract_identifiers("Write to help@bank.com or care@bank.co.in")["upiId"])

    def test_conflicting_values_are_dropped(self):
        r = extract_identifiers("A/c XX1234 to A/c XX5678, a@ybl b@ybl, Ref 634512345678 Ref 634512345679")
        self.assertEqual(set(r.values()), {None})

    def test_email_keeps_upi_name_and_reference(self):
        d = email("Rs.60.00 has been debited from account 1234 to VPA shitala@okaxis SHITALA STORE on 10-12-26. "
                  f"Your UPI transaction reference number is {REF}.")["data"]
        self.assertEqual((d["merchant"], d["upiId"], d["referenceNumber"], d["accountLast4"]),
                         ("SHITALA STORE", "shitala@okaxis", REF, "1234"))


class CardBillTests(unittest.TestCase):
    def test_bill_payment(self):
        for body in (
            "INR 5000.00 was debited from your account via UPI to CRED on 10-12-2026.",
            "INR 5000.00 was debited from your account XX1234 towards your HDFC Bank Credit Card on 10-12-2026.",
            "Payment of INR 5000.00 was credited to your credit card ending 1234 on 10-12-2026.",
            "Payment of Rs 5000.00 has been received on your HDFC Bank Credit Card XX1234 on 10-12-2026.",
        ):
            with self.subTest(body):
                self.assertEqual(email(body)["category"], "CARD_BILL_PAYMENT")

    def test_not_a_bill(self):
        for merchant, body, method, kind, expected in (
            ("SWIGGY", "INR 200 spent on your credit card at SWIGGY. Pay your credit card bill on time.", "CREDIT_CARD", "DEBIT", "FOOD_AND_DINING"),
            ("AMAZON", "Refund payment of INR 499 credited to your credit card", "CREDIT_CARD", "CREDIT", "UNCATEGORIZED"),
            ("CREDENCE STORES", "INR 200 debited via UPI", "UPI", "DEBIT", "UNCATEGORIZED"),
            ("RAHUL", "Payment of INR 500 credited to your account via UPI", "UPI", "CREDIT", "UNCATEGORIZED"),
        ):
            with self.subTest(merchant):
                self.assertEqual(categorize_transaction(merchant, body, method, kind), expected)


if __name__ == "__main__":
    unittest.main()
