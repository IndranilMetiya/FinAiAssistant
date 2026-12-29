"""Conservative local extraction of ONE investment confirmation per message.

No cloud model, password guessing, or storage of attachment contents.
Ambiguous/multi-row documents are deliberately not reconciled.
"""
import base64
import io
import logging
import re
from datetime import date, datetime
from decimal import Decimal, InvalidOperation

from fastapi import APIRouter
from pydantic import BaseModel, Field

logger = logging.getLogger("uvicorn.error")
router = APIRouter()

MAX_PDF_BYTES = 2_000_000
MAX_TEXT = 100_000

class InvestmentRequest(BaseModel):
    body: str = Field(default="", max_length=50_000)
    pdfs: list[str] = Field(default_factory=list, max_length=2)

LABELS = {
    "schemeName": r"(?:scheme\s+name|fund\s+scheme|scheme)",
    "amount": r"(?:investment\s+amount|amount\s+invested|purchase\s+amount|transaction\s+amount|sip\s+amount|gross\s+amount)(?:[ \t]*\((?:INR|Rs\.?|₹)\))?",
    "transactionDate": r"(?:transaction\s+date|purchase\s+date|allotment\s+date|investment\s+date|sip\s+date)",
    "nav": r"(?:nav(?:\s+per\s+unit)?|net\s+asset\s+value)",
    "units": r"(?:allotted\s+units|units\s+allotted|number\s+of\s+units|units)",
}
ALL_LABELS = "|".join(LABELS.values())
NUM = re.compile(r"(?:INR\s*|Rs\.?\s*|₹\s*)?((?:\d{1,2}(?:,\d{2})+,\d{3}|\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,8})?)(?![\d,.])", re.I)

def number(value, scale, max_value):
    m = NUM.match(value.strip())
    if not m or not re.fullmatch(r"(?:\s*(?:INR|Rs\.?|₹))?\s*", value.strip()[m.end():],re.I):
        return None
    try:
        n = Decimal(m[1].replace(",", ""))
        if not n.is_finite() or not 0 < n <= max_value or n != n.quantize(Decimal(1).scaleb(-scale)):
            return None
        return format(n, "f")
    except (InvalidOperation, ValueError):
        return None

def parse_date(value):
    # Date is never substituted with the email receive date.
    value = value.strip()
    for pattern in (
        r"\d{4}-\d{2}-\d{2}", r"\d{1,2}[/-]\d{1,2}[/-]\d{4}",
        r"\d{1,2}[- ](?:[A-Za-z]{3,9})[- ]\d{4}",
        r"[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}"
    ):
        match = re.match(pattern, value)
        if not match:
            continue
        v = match[0].replace(",", "")
        for fmt in ("%Y-%m-%d", "%d/%m/%Y", "%d-%m-%Y", "%d-%b-%Y", "%d-%B-%Y",
                    "%d %b %Y", "%d %B %Y", "%b %d %Y", "%B %d %Y"):
            try:
                d = datetime.strptime(v, fmt).date()
                if date(1990, 1, 1) <= d <= date.today():
                    return d.isoformat()
            except ValueError:
                continue
    return None

def scheme(value):
    # No folio/account/identity fields are intentionally retained.
    value = re.split(r"\s+(?:folio|pan|account|email|mobile|transaction\s+id|reference)\s*[:#]", value, maxsplit=1, flags=re.I)[0]
    value = value.strip(" :|-\t")
    if not 3 <= len(value) <= 255 or "@" in value or not any(c.isalpha() for c in value):
        return None
    if re.search(r"\b(?:folio|PAN|account number|mobile number)\b", value, re.I):
        return None
    return value

def extract_one(text):
    text = (text or "").replace("\xa0", " ").replace("\r", "\n")[:MAX_TEXT]
    values, ambiguous, repeated = {}, False, False
    for field, label in LABELS.items():
        # Require explicit label followed by : / = / table separator, or a
        # line break. Support text flattened from HTML with next-label cutoff.
        pattern = re.compile(
            rf"(?<!\w)(?P<label>{label})\s*(?:[:=|]\s*|\n\s*|[ \t]+)"
            rf"([^\n]{{1,260}}?)(?=\s+(?:{ALL_LABELS})\s*[:=|]|\n|$)", re.I
        )
        matches = []
        for m in pattern.finditer(text):
            raw = m[2].strip()
            if field == "schemeName":
                v = scheme(raw)
            elif field == "transactionDate":
                v = parse_date(raw)
            elif field == "amount":
                # Never reconcile a currency-less or non-INR amount.
                v = number(raw, 2, Decimal("9999999999999.99")) if re.search(
                    r"\bINR\b|\bRs\.?\s*|₹",m["label"]+" "+raw,re.I
                ) else None
            else:
                v = number(raw, 8, Decimal("9999999999999999.99999999"))
            if v is not None:
                matches.append(v)
        if field in ("schemeName", "transactionDate", "amount") and len(matches) > 1:
            repeated = True
        if field in ("amount", "nav", "units"):
            unique = {Decimal(v) for v in matches}
        else:
            unique = set(matches)
        if len(unique) == 1:
            values[field] = matches[0]
        elif len(unique) > 1:
            ambiguous = True
    # Multiple same-valued rows may be distinct investments; don't collapse.
    return values, ambiguous or repeated

def read_pdf(encoded):
    if len(encoded) > (MAX_PDF_BYTES * 4 // 3 + 16):
        return "", "PDF_TOO_LARGE"
    try:
        from pypdf import PdfReader
        data = base64.b64decode(encoded + "=" * (-len(encoded) % 4), altchars=b"-_", validate=True)
        if len(data) > MAX_PDF_BYTES or not data.startswith(b"%PDF-"):
            return "", "PDF_UNREADABLE"
        reader = PdfReader(io.BytesIO(data), strict=False)
        if reader.is_encrypted:
            return "", "PDF_ENCRYPTED"
        if len(reader.pages) > 15:
            return "", "PDF_TOO_MANY_PAGES"
        chunks = []
        size = 0
        for page in reader.pages:
            chunk = page.extract_text() or ""
            size += len(chunk)
            if size > MAX_TEXT:
                return "", "PDF_TOO_LARGE"
            chunks.append(chunk)
        text = "\n".join(chunks)
        return (text, "PDF_READ") if text.strip() else ("", "PDF_NO_TEXT")
    except Exception as exc:
        logger.info("INVESTMENT_PDF_UNREADABLE: type=%s", type(exc).__name__)
        return "", "PDF_UNREADABLE"

def extract_details(body, pdfs):
    documents = [("EMAIL_BODY", body)]
    pdf_state = "NO_PDF"
    for encoded in pdfs:
        text, state = read_pdf(encoded)
        if state != "PDF_READ":
            pdf_state = state
        elif pdf_state in ("NO_PDF", "PDF_READ"):
            pdf_state = "PDF_READ"
        if text:
            documents.append(("PDF_ATTACHMENT", text))
    candidates = []
    for source, text in documents:
        values, ambiguous = extract_one(text)
        if ambiguous:
            return {"status":"AMBIGUOUS", "source":source, "pdfStatus":pdf_state}
        if values:
            candidates.append((source, values))
    if not candidates:
        return {"status":"NO_DETAILS", "source":"NONE", "pdfStatus":pdf_state}
    # Do not construct one transaction by joining fields from unrelated documents.
    source, best = max(candidates, key=lambda item: len(item[1]))
    for _, other in candidates:
        for key in best.keys() & other.keys():
            same = Decimal(best[key]) == Decimal(other[key]) if key in ("amount","nav","units") else best[key].casefold() == other[key].casefold()
            if not same:
                return {"status":"AMBIGUOUS", "source":"MULTIPLE", "pdfStatus":pdf_state}
    missing = not {"schemeName", "amount", "transactionDate", "nav", "units"} <= best.keys()
    # Only full extracted rows with readable documents qualify for matching;
    # partial details still show in the dashboard.
    status = "PARTIAL" if missing or pdf_state not in ("NO_PDF", "PDF_READ") else "EXTRACTED"
    return {"status":status, "source":source, "pdfStatus":pdf_state, **best}

@router.post("/api/v1/extract/investment-details")
def investment_details(request: InvestmentRequest):
    result = extract_details(request.body, request.pdfs)
    logger.info("INVESTMENT_DETAIL: status=%s, source=%s, pdf_status=%s",
                result["status"], result["source"], result["pdfStatus"])
    return result
