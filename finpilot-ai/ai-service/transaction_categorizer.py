import re


CATEGORY_RULES = {
    "GROCERIES": [
        "INSTAMART", "BLINKIT", "ZEPTO",
        "BIGBASKET", "DMART"
    ],
    "FOOD_AND_DINING": [
        "SWIGGY", "ZOMATO", "KFC",
        "DOMINOS", "MCDONALDS"
    ],
    "SHOPPING": [
        "FLIPKART", "MYNTRA", "AJIO"
    ],
    "FUEL": [
        "INDIAN OIL", "HPCL", "BPCL",
        "NAYARA"
    ],
    "TRANSPORT": [
        "UBER", "OLA", "RAPIDO"
    ],
    "TRAVEL": [
        "IRCTC", "MAKEMYTRIP", "EASEMYTRIP"
    ],
    "ENTERTAINMENT": [
        "NETFLIX", "SPOTIFY", "BOOKMYSHOW"
    ],
    "UTILITIES": [
        "CESC", "WBSEDCL"
    ],
    "HEALTHCARE": [
        "APOLLO PHARMACY", "MEDPLUS"
    ]
}


def categorize_transaction(merchant):

    if not merchant:
        return "UNCATEGORIZED"

    merchant = re.sub(
        r"[^A-Z0-9]+",
        " ",
        merchant.upper()
    ).strip()

    for category, keywords in CATEGORY_RULES.items():

        for keyword in keywords:

            pattern = rf"\b{re.escape(keyword)}\b"

            if re.search(pattern, merchant):
                return category

    return "UNCATEGORIZED"