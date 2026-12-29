"""Synthetic statements only. Names, account digits and references are invented."""
import base64
import io
import unittest

from pypdf import PdfReader, PdfWriter

from statement_parser import StatementRequest, extract_statement, parse_statement

HEAD = "STATE BANK OF INDIA\nAccount Number : 00000031234561234\nIFS Code : SBIN0001234\nBalance as on 1 Dec 2026 : 10,000.00\n"
COLUMNS = "Txn Date  Value Date  Description  Ref No./Cheque No.  Debit  Credit  Balance\n"
SBI = HEAD + COLUMNS + """\
1 Dec 2026  1 Dec 2026  TO TRANSFER-UPI/DR/634512345678/SHITALA/SBIN/shitala@okaxis/Payment--   60.00     9,940.00
                        TRANSFER TO 4897690162094
3 Dec 2026  3 Dec 2026  BY TRANSFER-NEFT*HDFC0000001*N123456789*ACME LTD--     50,000.00   59,940.00
4 Dec 2026  4 Dec 2026  TO TRANSFER-INB SBI CARDS CREDIT CARD PAYMENT--   5,000.00     54,940.00
5 Dec 2026  5 Dec 2026  DEBIT-ACH DR INDIAN CLEARING CORP LTD--   2,500.00     52,440.00
Page 1 of 1
"""


def pdf(text, password=None):
    """A minimal one-page PDF with one text line per row."""
    lines = "".join(f"({l.replace(chr(92), '').replace('(', '[').replace(')', ']')}) Tj T*\n" for l in text.splitlines())
    stream = f"BT /F1 7 Tf 20 800 Td 10 TL\n{lines}ET".encode("latin-1")
    objects = [b"<</Type/Catalog/Pages 2 0 R>>", b"<</Type/Pages/Kids[3 0 R]/Count 1>>",
               b"<</Type/Page/Parent 2 0 R/MediaBox[0 0 900 842]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>",
               b"<</Length %d>>stream\n%s\nendstream" % (len(stream), stream),
               b"<</Type/Font/Subtype/Type1/BaseFont/Courier/Encoding/WinAnsiEncoding>>"]
    data, offsets = b"%PDF-1.4\n", []
    for number, body in enumerate(objects, 1):
        offsets.append(len(data))
        data += b"%d 0 obj\n%s\nendobj\n" % (number, body)
    start = len(data)
    data += b"xref\n0 6\n0000000000 65535 f \n" + b"".join(b"%010d 00000 n \n" % o for o in offsets)
    data += b"trailer\n<</Root 1 0 R/Size 6>>\nstartxref\n%d\n%%%%EOF" % start
    writer = PdfWriter(clone_from=PdfReader(io.BytesIO(data)))
    if password:
        writer.encrypt(password, algorithm="AES-256")
    out = io.BytesIO()
    writer.write(out)
    return base64.b64encode(out.getvalue()).decode()


def read(text, **kwargs):
    return extract_statement(StatementRequest(pdf=pdf(text, kwargs.get("lock")), password=kwargs.get("password")))


class StatementTests(unittest.TestCase):
    def test_sbi_rows(self):
        r = read(SBI)
        self.assertEqual((r["status"], r["bank"], r["accountLast4"], r["periodFrom"], r["periodTo"]),
                         ("READ", "SBI", "1234", "2026-12-01", "2026-12-05"))
        self.assertEqual(r["unread"], [])
        self.assertEqual([(x["transactionType"], x["amount"], x["category"]) for x in r["rows"]], [
            ("DEBIT", "60.00", "UNCATEGORIZED"), ("CREDIT", "50000.00", "UNCATEGORIZED"),
            ("DEBIT", "5000.00", "CARD_BILL_PAYMENT"), ("DEBIT", "2500.00", "INVESTMENT_PURCHASE")])
        self.assertEqual([x["merchant"] for x in r["rows"]],
                         ["SHITALA", "ACME LTD", "SBI CARDS CREDIT CARD PAYMENT", "INDIAN CLEARING CORP LTD"])
        first = r["rows"][0]
        self.assertEqual((first["merchant"], first["paymentMethod"], first["upiId"], first["referenceNumber"]),
                         ("SHITALA", "UPI", "shitala@okaxis", "634512345678"))

    def test_password(self):
        self.assertEqual(read(SBI, lock="secret1")["status"], "PASSWORD_REQUIRED")
        self.assertEqual(read(SBI, lock="secret1", password="nope")["status"], "PASSWORD_WRONG")
        self.assertEqual(len(read(SBI, lock="secret1", password="secret1")["rows"]), 4)

    def test_several_passwords(self):
        locked = pdf(SBI, "secret1")
        r = extract_statement(StatementRequest(pdf=locked, passwords=["a", "b", "secret1", "c"]))
        self.assertEqual((r["status"], r["passwordIndex"], len(r["rows"])), ("READ", 2, 4))
        r = extract_statement(StatementRequest(pdf=locked, passwords=["a", "b"]))
        self.assertEqual((r["status"], r["passwordIndex"]), ("PASSWORD_WRONG", None))
        self.assertIsNone(extract_statement(StatementRequest(pdf=pdf(SBI), passwords=["a"]))["passwordIndex"])

    def test_wrong_amount_is_reported_not_imported(self):
        r = read(SBI.replace("5,000.00     54", "5,100.00     54"))
        self.assertEqual(len(r["rows"]), 3)
        self.assertEqual([u["date"] for u in r["unread"]], ["2026-12-04"])

    def test_missing_row_is_noticed(self):
        lines = [l for l in SBI.splitlines() if not l.startswith("3 Dec")]
        r = read("\n".join(lines))
        self.assertEqual([u["date"] for u in r["unread"]], ["2026-12-04"])

    def test_newest_first_and_one_cell_per_line(self):
        cells = HEAD + "\n".join(["05/12/2026", "05/12/2026", "UPI/DR/634500000002/CITY STORE/UTIB/c@ybl/x", "-", "40.00", "9,900.00",
                                  "02/12/2026", "02/12/2026", "UPI/DR/634500000001/SHITALA/UTIB/s@ybl/x", "-", "60.00", "9,940.00"])
        rows = parse_statement([cells])["rows"]
        self.assertEqual([(x["merchant"], x["amount"], x["transactionType"]) for x in rows],
                         [("SHITALA", "60.00", "DEBIT"), ("CITY STORE", "40.00", "DEBIT")])

    def test_dr_cr_and_hyphen_layout(self):
        text = ("HDFC BANK\nAccount No : XXXXXX4321\nOpening Balance 1,000.00\n"
                "01/12/26 UPI-ZEPTO-zepto@ybl-YESB0000001-634512345678-PAY 200.00 800.00\n"
                "02/12/26 ATM WDL KOLKATA 900.00 100.00 Dr\n")
        r = parse_statement([text])
        self.assertEqual([(x["merchant"], x["amount"], x["transactionType"]) for x in r["rows"]],
                         [("ZEPTO", "200.00", "DEBIT"), ("ATM WITHDRAWAL", "900.00", "DEBIT")])
        self.assertEqual((r["bank"], r["accountLast4"]), ("HDFC Bank", "4321"))

    def test_year_on_the_next_line(self):
        text = (HEAD + "12 Dec  12 Dec  TO TRANSFER-UPI/DR/634512345678/SHITALA/SBIN/s@ybl/x  60.00  9,940.00\n2026  2026  TRANSFER TO 4897690162094\n"
                "5 Dec   5 Dec   TO TRANSFER-UPI/DR/634512345679/CITY STORE/SBIN/c@ybl/x  40.00  9,900.00\n2026  2026\n")
        self.assertEqual([(x["transactionDate"][:10], x["merchant"], x["amount"]) for x in parse_statement([text])["rows"]],
                         [("2026-12-12", "SHITALA", "60.00"), ("2026-12-05", "CITY STORE", "40.00")])

    def test_dates_broken_over_lines(self):
        for first, second in (("12\nDec\n2026", "13 Dec\n2026"), ("12-12-\n26", "13-12-\n26"), ("12/12/\n2026", "13/12/\n2026")):
            text = HEAD + "".join(f"{day}\n{day}\nWDL TFR UPI/DR/{ref}/SHITALA/SBIN/s@ybl/x\n{amounts}\n" for day, ref, amounts in (
                (first, "634512345678", "60.00 9,940.00"), (second, "634512345679", "40.00 9,900.00")))
            self.assertEqual([(x["transactionDate"][:10], x["merchant"], x["amount"]) for x in parse_statement([text])["rows"]],
                             [("2026-12-12", "SHITALA", "60.00"), ("2026-12-13", "SHITALA", "40.00")], first)

    def test_cut_off_upi_id_is_ignored(self):
        for shown, expected in (("bigbasket@okaxis/x", "bigbasket@okaxis"), ("bigb\nasket@okaxis/x", None), ("bigbasket@ok\naxis/x", None)):
            rows = parse_statement([HEAD + f"1 Dec 2026  WDL TFR UPI/DR/634512345678/BIGBASKET/SBIN/{shown}  60.00  9,940.00\n"])["rows"]
            self.assertEqual([(x["merchant"], x["upiId"]) for x in rows], [("BIGBASKET", expected)])

    def test_opening_balance_with_currency_or_minus(self):
        for opening, balance in (("Rs.1,000.00", "800.00"), ("-1,000.00", "-1,200.00"), ("1,000.00 Dr", "1,200.00 Dr")):
            rows = parse_statement([f"Opening Balance {opening}\n01/12/2026 ZEPTO 200.00 {balance}\n"])["rows"]
            self.assertEqual([(x["amount"], x["transactionType"]) for x in rows], [("200.00", "DEBIT")], opening)

    def test_same_row_keeps_its_key_in_an_overlapping_statement(self):
        later = [l for l in SBI.splitlines() if not l.startswith("1 Dec") and "4897690162094" not in l]
        later = "\n".join(later).replace(": 10,000.00", ": 9,940.00")
        self.assertEqual({x["key"] for x in read(later)["rows"]}, {x["key"] for x in read(SBI)["rows"][1:]})

    def test_identical_payments_stay_separate(self):
        text = ("Opening Balance 100.00\n01/12/2026 UPI/DR/634500000001/TEA/x 10.00 90.00\n"
                "01/12/2026 UPI/CR/634500000002/TEA/x 10.00 100.00\n01/12/2026 UPI/DR/634500000003/TEA/x 10.00 90.00\n")
        self.assertEqual(len({x["key"] for x in parse_statement([text])["rows"]}), 3)

    def test_unsupported_files(self):
        self.assertEqual(read("Dear customer, 01/12/2026 hello")["status"], "NOT_RECOGNIZED")
        self.assertEqual(read("Credit Card Statement\nMinimum Amount Due 500.00\nNo payments")["status"], "CARD_STATEMENT")
        junk = base64.b64encode(b"not a pdf").decode()
        self.assertEqual(extract_statement(StatementRequest(pdf=junk))["status"], "UNREADABLE")


if __name__ == "__main__":
    unittest.main()
