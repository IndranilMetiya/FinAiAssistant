import re

CATEGORY_RULES = {
    "GROCERIES": ["AMAZON PAY IN GROCERY", "AMAZON FRESH", "INSTAMART", "BLINKIT", "ZEPTO", "BIGBASKET", "DMART"],
    "FOOD_AND_DINING": ["SWIGGY", "ZOMATO", "KFC", "DOMINOS", "MCDONALDS"],
    "SHOPPING": ["AMAZON PAY IN E COMMERCE", "FLIPKART", "MYNTRA", "AJIO"],
    "FUEL": ["INDIAN OIL", "HPCL", "BPCL", "NAYARA"],
    "TRANSPORT": ["UBER", "OLA", "RAPIDO"],
    "TRAVEL": ["IRCTC", "MAKEMYTRIP", "EASEMYTRIP"],
    "ENTERTAINMENT": ["NETFLIX", "SPOTIFY", "BOOKMYSHOW"],
    "UTILITIES": ["CESC", "WBSEDCL"],
    "HEALTHCARE": ["APOLLO PHARMACY", "MEDPLUS"],
}

SELF_TRANSFER_PATTERNS = [
    r"\bself[\s-]+transfer\b",
    r"\btransfer(?:red)?\s+to\s+(?:your|my)\s+own\s+(?:bank\s+)?account\b",
    r"\btransfer\s+between\s+(?:your|my)\s+own\s+accounts\b",
]
TRANSFER_PATTERNS = [
    r"\bp2p\s+(?:transfer|payment)\b",
    r"\bperson[\s-]+to[\s-]+person\s+(?:transfer|payment)\b",
    r"\bpersonal\s+transfer\b",
]
FUND = re.compile(r"\b(?:MUTUAL FUND|MIRAE ASSET|MOTILAL OSWAL|NIPPON INDIA|QUANT MF|SBI MF)\b")
PURCHASE = re.compile(r"\b(?:SIP|SYSTEMATIC INVESTMENT PLAN|MUTUAL FUND PURCHASE|MF PURCHASE)\b", re.I)
REDEMPTION = re.compile(r"\b(?:REDEMPTION|REDEEMED)\b", re.I)


def normalize_merchant(value):
    return re.sub(r"[^A-Z0-9]+", " ", (value or "").upper()).strip()


def categorize_transaction(merchant, email_body="", payment_method=None, transaction_type=None):
    merchant = normalize_merchant(merchant)
    email_body = email_body or ""
    payment_method = (payment_method or "").upper()
    if payment_method in ("UPI", "BANK_TRANSFER"):
        if any(re.search(p, email_body, re.I) for p in SELF_TRANSFER_PATTERNS):
            return "SELF_TRANSFER"
    # Only bank cash-flow candidates with an identified fund and explicit intent.
    if payment_method in ("UPI", "BANK_TRANSFER") and FUND.search(merchant):
        if transaction_type == "DEBIT" and PURCHASE.search(email_body):
            return "INVESTMENT_PURCHASE"
        if transaction_type == "CREDIT" and REDEMPTION.search(email_body):
            return "INVESTMENT_REDEMPTION"
    for category, keywords in CATEGORY_RULES.items():
        if any(re.search(rf"\b{re.escape(keyword)}\b", merchant) for keyword in keywords):
            return category
    if payment_method in ("UPI", "BANK_TRANSFER"):
        if any(re.search(p, email_body, re.I) for p in TRANSFER_PATTERNS):
            return "TRANSFER"
    return "UNCATEGORIZED"
