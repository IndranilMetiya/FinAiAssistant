"""Synthetic card statements only. Names, card digits and amounts are invented."""
import unittest

from statement_parser import parse_statement

ICICI = """ICICI Bank Credit Card Statement
Total Amount due `2,299.50   Minimum Amount due `120.00
Previous Balance `1,000.00  Purchases / Charges `2,799.50  Cash Advances `0.00  Payments / Credits `1,500.00
Date SerNo. Transaction Details Reward Points Intl.# amount Amount (in`)
4315XXXXXXXX1234
13/11/2026 12345678901 BBPS Payment received 0 1,000.00 CR
14/11/2026 12345678902 SWIGGY BANGALORE IN 5 349.50
15/11/2026 12345678903 AMAZON REFUND IN 0 500.00 CR
16/11/2026 12345678904 CLOUD HOST USA 40 USD 25.00 2,000.00
17/11/2026 12345678905 TEA HOUSE KOLKATA IN 2 450.00
"""


def rows(result):
    return [(r["transactionType"], r["amount"], r["merchant"], r["category"], r["accountLast4"]) for r in result["rows"]]


class CardStatementTests(unittest.TestCase):
    def test_icici_layout_adds_up(self):
        r = parse_statement([ICICI])
        self.assertEqual((r["status"], r["type"], r["verified"], r["bank"], r["accountLast4"]),
                         ("READ", "CARD", True, "ICICI Bank", "1234"))
        self.assertEqual(rows(r), [
            ("CREDIT", "1000.00", "BBPS Payment received", "CARD_BILL_PAYMENT", "1234"),
            ("DEBIT", "349.50", "SWIGGY BANGALORE", "FOOD_AND_DINING", "1234"),
            ("CREDIT", "500.00", "AMAZON REFUND", "UNCATEGORIZED", "1234"),
            ("DEBIT", "2000.00", "CLOUD HOST USA", "UNCATEGORIZED", "1234"),
            ("DEBIT", "450.00", "TEA HOUSE KOLKATA", "UNCATEGORIZED", "1234")])
        self.assertEqual(r["periodFrom"], "2026-11-13")

    def test_missing_row_is_not_verified(self):
        r = parse_statement([ICICI.replace("17/11/2026 12345678905 TEA HOUSE KOLKATA IN 2 450.00\n", "")])
        self.assertEqual((r["status"], r["verified"], len(r["rows"])), ("READ", False, 4))

    def test_summary_column_on_the_left(self):
        side = ICICI.replace("14/11/2026", "Credit Limit (Including cash)     14/11/2026")
        self.assertEqual(rows(parse_statement([side])), rows(parse_statement([ICICI])))

    def test_one_cell_per_line(self):
        cells = ICICI.replace("14/11/2026 12345678902 SWIGGY BANGALORE IN 5 349.50", "14/11/2026\n12345678902\nSWIGGY BANGALORE IN\n5 349.50")
        self.assertEqual(rows(parse_statement([cells])), rows(parse_statement([ICICI])))

    def test_other_banks(self):
        hdfc = ("HDFC Bank Credit Card Statement\nTotal Dues 600.00\nCard No: 5522 60XX XXXX 4321\nPayment/Credits 400.00 Purchases 1,000.00\n"
                "13/11/2026| 10:22 BOOK SHOP DELHI C 1,000.00 l\n14/11/2026| 18:01 CC PAYMENT + C 400.00 l\n")
        sbi = ("SBI Card\nTotal Amount Due 700.00\nXXXX XXXX XXXX 9876\nPurchases 900.00 Payments 200.00\n"
               "13 Nov 26 GROCER PATNA IN 900.00 D\n14 Nov 26 PAYMENT RECEIVED 000PP1 200.00 C\n")
        for text, last4, expected in ((hdfc, "4321", ["DEBIT", "CREDIT"]), (sbi, "9876", ["DEBIT", "CREDIT"])):
            r = parse_statement([text])
            self.assertEqual(([x["transactionType"] for x in r["rows"]], r["verified"], r["accountLast4"]), (expected, True, last4))

    def test_add_on_card_and_repeats(self):
        text = ("Total Amount Due 40.00\n4315XXXXXXXX1111\n13/11/2026 TEA 10.00\n13/11/2026 TEA 10.00\n"
                "4315XXXXXXXX2222\n13/11/2026 TEA 20.00\n")
        r = parse_statement([text])
        self.assertEqual([x["accountLast4"] for x in r["rows"]], ["1111", "1111", "2222"])
        self.assertIsNone(r["accountLast4"])
        self.assertEqual(len({x["key"] for x in r["rows"]}), 3)

    def test_unreadable_card_layout(self):
        self.assertEqual(parse_statement(["Minimum Amount Due 500.00\nno rows here"])["status"], "CARD_STATEMENT")


if __name__ == "__main__":
    unittest.main()
