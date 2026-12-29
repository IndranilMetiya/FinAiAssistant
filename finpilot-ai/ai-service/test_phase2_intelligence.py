"""Run from the existing ai-service directory: python -m unittest test_phase2_intelligence"""
import base64
import unittest
from datetime import datetime
from decimal import Decimal
from email.message import EmailMessage
from unittest.mock import patch

from schemas import EmailRequest
from transaction_categorizer import categorize_transaction
from evidence_validator import verify_amount_evidence
from rule_only_router import extract_rule_candidate
from bank_alert_verifier import BankVerificationRequest, verify_bank_alert

BODY = ("Dear Customer, your ICICI credit card has been used for a transaction of "
        "INR 854.00 on Dec 20, 2026 at 11:47:06. Info: FLIPKART. "
        "Available balance INR 45000.00.")
DATE = "Sun, 20 Dec 2026 11:49:06 +0530"
RECEIVED = int(datetime.fromisoformat("2026-12-20T11:49:08+05:30").timestamp() * 1000)

def test_message():
    msg = EmailMessage()
    msg["From"] = "ICICI Bank <credit_cards@icici.bank.in>"
    msg["To"] = "test@example.com"
    msg["Subject"] = "Transaction alert"
    msg["Date"] = DATE
    msg["Message-ID"] = "<synthetic-test-01@example.com>"
    msg.set_content(BODY)
    # A claimant can add this header; it is not sufficient for verification.
    msg["Authentication-Results"] = "mx.google.com; dkim=pass header.d=icici.bank.in"
    return msg.as_bytes(policy=msg.policy.clone(linesep="\r\n"))

def request(raw, **overrides):
    values = dict(raw=base64.urlsafe_b64encode(raw).decode().rstrip("="),
        recipient="test@example.com", messageId="synthetic-message", receivedAtEpochMillis=RECEIVED,
        amount="854.00", merchant="FLIPKART", transactionDate="2026-12-20T11:47:06+05:30")
    values.update(overrides)
    return BankVerificationRequest(**values)

class Phase2Tests(unittest.TestCase):
    def test_evidence_ignores_balance(self):
        self.assertEqual(verify_amount_evidence(BODY, Decimal("854")), "MATCHED")
        self.assertEqual(verify_amount_evidence(BODY, Decimal("45000")), "MISMATCH")

    def test_evidence_rejects_multiple_amount_events(self):
        self.assertEqual(verify_amount_evidence("INR 100 debited and INR 100 credited", "100"), "AMBIGUOUS")
        self.assertEqual(verify_amount_evidence("Available balance INR 100", "100"), "NOT_FOUND")

    def test_rule_candidate_includes_evidence(self):
        result = extract_rule_candidate(EmailRequest(id="synthetic-id", sender="credit_cards@icici.bank.in",
            subject="Transaction alert", date=DATE, body=BODY, receivedAtEpochMillis=RECEIVED))
        self.assertEqual(result["amountEvidenceStatus"], "MATCHED")
        self.assertEqual(result["data"]["transactionTimeSource"], "BANK_REPORTED")
        self.assertEqual(result["category"], "SHOPPING")

    def test_investment_category_needs_explicit_intent(self):
        self.assertEqual(categorize_transaction("SBI MUTUAL FUND", "SIP payment", "BANK_TRANSFER", "DEBIT"), "INVESTMENT_PURCHASE")
        self.assertEqual(categorize_transaction("SBI MUTUAL FUND", "Redemption completed", "BANK_TRANSFER", "CREDIT"), "INVESTMENT_REDEMPTION")
        self.assertEqual(categorize_transaction("SBI MUTUAL FUND", "Payment", "BANK_TRANSFER", "DEBIT"), "UNCATEGORIZED")

    def test_spoofed_result_is_not_verification(self):
        self.assertFalse(verify_bank_alert(request(test_message()))["verified"])

    def test_wrong_recipient_and_amount(self):
        self.assertEqual(verify_bank_alert(request(test_message(), recipient="different@example.com"))["reason"], "RECIPIENT_MISMATCH")
        self.assertEqual(verify_bank_alert(request(test_message(), amount="999.00"))["reason"], "SIGNED_CONTENT_MISMATCH")

    def test_real_dkim_with_test_key(self):
        try:
            import dkim
            import dns.resolver
            from cryptography.hazmat.primitives.asymmetric import rsa
            from cryptography.hazmat.primitives import serialization
        except ImportError:
            self.skipTest("Install dkimpy dnspython cryptography to run signing test")
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        private = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL, serialization.NoEncryption())
        public = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        raw = test_message()
        signature = dkim.sign(raw, b"finpilot-test", b"icici.bank.in", private, include_headers=[
            b"from", b"to", b"subject", b"date", b"message-id", b"content-type", b"content-transfer-encoding", b"mime-version"
        ])
        class TXT:
            strings = [b"v=DKIM1; k=rsa; p=" + base64.b64encode(public)]
        # Local test DNS only; this does not assert anything about a real bank or key.
        with patch.object(dns.resolver, "resolve", return_value=[TXT()]):
            self.assertTrue(verify_bank_alert(request(signature + raw))["verified"])
            changed = raw.replace(b"INR 854.00", b"INR 999.00")
            self.assertFalse(verify_bank_alert(request(signature + changed, amount="999.00"))["verified"])

if __name__ == "__main__":
    unittest.main()
