import base64
import io
import unittest
from pypdf import PdfWriter
from pypdf.generic import NameObject, DictionaryObject, DecodedStreamObject
from investment_detail_router import extract_details

BODY = """Scheme Name: Example Growth Direct Plan
Investment Amount: INR 5,000.00
Transaction Date: 07/12/2025
NAV: 125.45
Allotted Units: 39.8565"""

# Real synthetic PDF bytes, not a mocked extractor.
def pdf(text, encrypted=False):
    writer=PdfWriter()
    page=writer.add_blank_page(width=600,height=800)
    font=DictionaryObject({NameObject("/Type"):NameObject("/Font"),NameObject("/Subtype"):NameObject("/Type1"),NameObject("/BaseFont"):NameObject("/Helvetica")})
    page[NameObject("/Resources")]=DictionaryObject({NameObject("/Font"):DictionaryObject({NameObject("/F1"):font})})
    lines=["BT /F1 12 Tf 40 750 Td 18 TL"]
    for i,line in enumerate(text.splitlines()):
        escaped=line.replace("\\","\\\\").replace("(","\\(").replace(")","\\)")
        lines.append(("T* " if i else "")+"("+escaped+") Tj")
    lines.append("ET")
    stream=DecodedStreamObject()
    stream.set_data("\n".join(lines).encode("ascii"))
    page[NameObject("/Contents")]=writer._add_object(stream)
    if encrypted: writer.encrypt("test-password")
    out=io.BytesIO();writer.write(out)
    return base64.urlsafe_b64encode(out.getvalue()).decode()

class InvestmentTests(unittest.TestCase):
    def test_complete_body(self):
        r=extract_details(BODY,[])
        self.assertEqual(r["status"],"EXTRACTED")
        self.assertEqual(r["amount"],"5000.00")
        self.assertEqual(r["transactionDate"],"2025-12-07")
    def test_pdf(self):
        r=extract_details("",[pdf(BODY)])
        self.assertEqual(r["status"],"EXTRACTED")
        self.assertEqual(r["source"],"PDF_ATTACHMENT")
        self.assertEqual(r["units"],"39.8565")
    def test_encrypted(self):
        r=extract_details("",[pdf(BODY,True)])
        self.assertEqual(r["status"],"NO_DETAILS")
        self.assertEqual(r["pdfStatus"],"PDF_ENCRYPTED")
    def test_conflicting_amounts(self):
        r=extract_details(BODY+"\nInvestment Amount: INR 6,000.00",[])
        self.assertEqual(r["status"],"AMBIGUOUS")
        self.assertNotIn("amount",r)
    def test_conflicting_documents(self):
        r=extract_details(BODY,[pdf(BODY.replace("5,000","6,000"))])
        self.assertEqual(r["status"],"AMBIGUOUS")
    def test_balance_not_transaction(self):
        r=extract_details("Available balance: INR 5000.00\nNAV: 125",[])
        self.assertNotIn("amount",r)
    def test_partial_missing_currency(self):
        r=extract_details(BODY.replace("INR ",""),[])
        self.assertEqual(r["status"],"PARTIAL")
        self.assertNotIn("amount",r)
    def test_duplicate_rows_even_same_amount(self):
        self.assertEqual(extract_details(BODY+"\n"+BODY,[])["status"],"AMBIGUOUS")
    def test_pdf_body_same_confirmation(self):
        self.assertEqual(extract_details(BODY,[pdf(BODY)])["status"],"EXTRACTED")
    def test_never_fill_missing_date_from_receipt(self):
        r=extract_details(BODY.replace("Transaction Date: 07/12/2025",""),[])
        self.assertEqual(r["status"],"PARTIAL")
        self.assertNotIn("transactionDate",r)

if __name__=="__main__":
    unittest.main()
