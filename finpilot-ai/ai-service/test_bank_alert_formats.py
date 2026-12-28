"""Synthetic fixtures. No real email addresses or card details from the user's PDF."""
import unittest
import base64
from decimal import Decimal
from datetime import datetime
from email import policy
from email.message import EmailMessage
from unittest.mock import patch

from schemas import EmailRequest
from transaction_parser import extract_transaction
from evidence_validator import verify_amount_evidence
from rule_only_router import extract_rule_candidate
from bank_alert_verifier import verify_bank_alert, BankVerificationRequest, _signed_body

AXIS = """Dear Customer,
Here's the summary of your Axis Bank Credit Card Transaction:
Transaction Amount: INR 150
Merchant Name: SAMPLE STORE
Axis Bank Credit Card No. XX1234
Date & Time: 24-12-2026, 17:05:23 IST
Available Limit*: INR 174380.44
Total Credit Limit*: INR 183000
"""
AXIS_SUBJECT = "INR 150 spent on credit card no. XX1234"
ICICI = """<html><head><style>p { color: black }</style></head>
<body><p>Dear Customer, your ICICI credit card has been used for a transaction of
INR 854.00 on Dec 20, 2026 at 11:47:06. Info: FLIPKART.</p>
<p>Available balance INR 45000.00.</p></body></html>"""
DATE = "Sun, 20 Dec 2026 11:49:06 +0530"
RECEIVED = int(datetime.fromisoformat("2026-12-20T11:49:08+05:30").timestamp()*1000)

def axis(body=AXIS, subject=AXIS_SUBJECT):
    return EmailRequest(id="axis-test",sender="Axis Bank Alerts <alerts@axis.bank.in>",
                        subject=subject,date="Thu, 24 Dec 2026 17:05:24 +0530",body=body)

def html_message(html=ICICI):
    m=EmailMessage()
    m["From"]="ICICI Bank <credit_cards@icici.bank.in>"
    m["To"]="test@example.com"
    m["Subject"]="Transaction alert"
    m["Date"]=DATE
    m["Message-ID"]="<synthetic-html@example.com>"
    m["Authentication-Results"]="mx.google.com; dkim=pass header.d=icici.bank.in"
    m.set_content(html,subtype="html")
    return m

def request(raw,amount="854.00"):
    return BankVerificationRequest(raw=base64.urlsafe_b64encode(raw).decode(),
        recipient="test@example.com",messageId="html-test",receivedAtEpochMillis=RECEIVED,
        amount=amount,merchant="FLIPKART",transactionDate="2026-12-20T11:47:06+05:30")

class BankFormatTests(unittest.TestCase):
    def test_axis_labelled(self):
        result=extract_rule_candidate(axis())
        self.assertEqual(result["data"]["amount"],"150")
        self.assertEqual(result["data"]["merchant"],"SAMPLE STORE")
        self.assertEqual(result["data"]["transactionDate"],"2026-12-24T17:05:23+05:30")
        self.assertEqual(result["data"]["paymentMethod"],"CREDIT_CARD")
        self.assertEqual(result["data"]["transactionType"],"DEBIT")
        self.assertEqual(result["amountEvidenceStatus"],"MATCHED")
    def test_axis_ignores_limits(self):
        self.assertEqual(verify_amount_evidence(AXIS,Decimal("174380.44")),"MISMATCH")
    def test_axis_subject_amount_mismatch(self):
        self.assertIsNone(extract_transaction(axis(subject=AXIS_SUBJECT.replace("150","151"))))
    def test_axis_mask_mismatch(self):
        self.assertIsNone(extract_transaction(axis(subject=AXIS_SUBJECT.replace("1234","5678"))))
    def test_axis_repeated_transaction_rejected(self):
        self.assertIsNone(extract_transaction(axis(body=AXIS+AXIS)))
        self.assertEqual(verify_amount_evidence(AXIS+AXIS,"150"),"AMBIGUOUS")
    def test_axis_missing_date(self):
        self.assertIsNone(extract_transaction(axis(AXIS.replace("Date & Time: 24-12-2026, 17:05:23 IST",""))))
    def test_html_body_visible_text(self):
        self.assertIn("INR 854.00",_signed_body(html_message()))
    def test_html_forged_header_not_verified(self):
        raw=html_message().as_bytes(policy=policy.SMTP)
        self.assertFalse(verify_bank_alert(request(raw))["verified"])
    def test_html_amount_mismatch(self):
        raw=html_message().as_bytes(policy=policy.SMTP)
        self.assertEqual(verify_bank_alert(request(raw,"999.00"))["reason"],"SIGNED_CONTENT_MISMATCH")
    def test_html_multiple_parts_rejected(self):
        message=html_message()
        message.make_mixed()
        extra=EmailMessage()
        extra.set_content(ICICI,subtype="html")
        message.attach(extra)
        self.assertIsNone(_signed_body(message))
    def test_html_signed_with_local_test_key(self):
        try:
            import dkim
            import dns.resolver
            from cryptography.hazmat.primitives.asymmetric import rsa
            from cryptography.hazmat.primitives import serialization
        except ImportError:
            self.skipTest("Install dkimpy dnspython cryptography")
        key=rsa.generate_private_key(public_exponent=65537,key_size=2048)
        private=key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.TraditionalOpenSSL,serialization.NoEncryption())
        public=key.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)
        raw=html_message().as_bytes(policy=policy.SMTP)
        signature=dkim.sign(raw,b"test",b"icici.bank.in",private,include_headers=[
            b"from",b"to",b"subject",b"date",b"message-id",b"content-type",b"content-transfer-encoding",b"mime-version"])
        class TXT:
            strings=[b"v=DKIM1; k=rsa; p="+base64.b64encode(public)]
        with patch.object(dns.resolver,"resolve",return_value=[TXT()]):
            self.assertTrue(verify_bank_alert(request(signature+raw))["verified"])
            tampered=raw.replace(b"INR 854.00",b"INR 999.00")
            self.assertNotEqual(tampered,raw)
            self.assertFalse(verify_bank_alert(request(signature+tampered,"999.00"))["verified"])

if __name__=="__main__":
    unittest.main()
