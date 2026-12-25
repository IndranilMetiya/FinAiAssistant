import re


CATEGORY_RULES = {

    "GROCERIES": [
        "AMAZON PAY IN GROCERY",
        "AMAZON FRESH",
        "INSTAMART",
        "BLINKIT",
        "ZEPTO",
        "BIGBASKET",
        "DMART"
    ],

    "FOOD_AND_DINING": [
        "SWIGGY",
        "ZOMATO",
        "KFC",
        "DOMINOS",
        "MCDONALDS"
    ],

    "SHOPPING": [
        "AMAZON PAY IN E COMMERCE",
        "FLIPKART",
        "MYNTRA",
        "AJIO"
    ],

    "FUEL": [
        "INDIAN OIL",
        "HPCL",
        "BPCL",
        "NAYARA"
    ],

    "TRANSPORT": [
        "UBER",
        "OLA",
        "RAPIDO"
    ],

    "TRAVEL": [
        "IRCTC",
        "MAKEMYTRIP",
        "EASEMYTRIP"
    ],

    "ENTERTAINMENT": [
        "NETFLIX",
        "SPOTIFY",
        "BOOKMYSHOW"
    ],

    "UTILITIES": [
        "CESC",
        "WBSEDCL"
    ],

    "HEALTHCARE": [
        "APOLLO PHARMACY",
        "MEDPLUS"
    ]
}


SELF_TRANSFER_PATTERNS = [

    r"\bself[\s-]+transfer\b",

    r"\btransfer(?:red)?\s+to\s+"
    r"(?:your|my)\s+own\s+(?:bank\s+)?account\b",

    r"\btransfer\s+between\s+"
    r"(?:your|my)\s+own\s+accounts\b"
]


TRANSFER_PATTERNS = [

    r"\bp2p\s+(?:transfer|payment)\b",

    r"\bperson[\s-]+to[\s-]+person\s+"
    r"(?:transfer|payment)\b",

    r"\bpersonal\s+transfer\b"
]


def normalize_merchant(value):

    return re.sub(
        r"[^A-Z0-9]+",
        " ",
        (value or "").upper()
    ).strip()


def categorize_transaction(
    merchant,
    email_body="",
    payment_method=None
):

    merchant = normalize_merchant(merchant)

    email_body = email_body or ""

    payment_method = (payment_method or "").upper()

    # 1. Identify explicit self-transfers

    if payment_method in ("UPI", "BANK_TRANSFER"):

        if any(
            re.search(
                pattern,
                email_body,
                re.IGNORECASE
            )
            for pattern in SELF_TRANSFER_PATTERNS
        ):
            return "SELF_TRANSFER"

    # 2. Identify known merchants

    for category, keywords in CATEGORY_RULES.items():

        for keyword in keywords:

            if re.search(
                rf"\b{re.escape(keyword)}\b",
                merchant
            ):
                return category

    # 3. Identify personal transfers

    if payment_method in ("UPI", "BANK_TRANSFER"):

        if any(
            re.search(
                pattern,
                email_body,
                re.IGNORECASE
            )
            for pattern in TRANSFER_PATTERNS
        ):
            return "TRANSFER"

    # 4. Unknown transaction category

    return "UNCATEGORIZED"