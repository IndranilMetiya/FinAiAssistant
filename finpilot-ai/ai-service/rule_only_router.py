from decimal import InvalidOperation

from fastapi import APIRouter, HTTPException

from schemas import EmailRequest, TransactionResponse
from transaction_parser import extract_transaction
from transaction_validator import validate_transaction
from transaction_categorizer import categorize_transaction

router = APIRouter()


@router.post(
    "/api/v1/extract/rule-only",
    response_model=TransactionResponse
)
def extract_rule_only(email: EmailRequest):

    try:
        transaction = extract_transaction(email)

    except (ValueError, InvalidOperation):
        raise HTTPException(
            status_code=422,
            detail="Invalid transaction format"
        )

    if transaction is None:
        raise HTTPException(
            status_code=422,
            detail="Unsupported transaction email"
        )

    return transaction


@router.post("/api/v1/extract/rule-candidate")
def extract_rule_candidate(email: EmailRequest):

    transaction = extract_rule_only(email)

    data = transaction.model_dump(mode="json")

    data["isTransaction"] = True

    data["amount"] = str(transaction.amount)

    errors = validate_transaction(data)

    if errors:
        raise HTTPException(
            status_code=422,
            detail="Transaction validation failed"
        )

    category = categorize_transaction(
        merchant=data.get("merchant"),
        email_body=email.body,
        payment_method=data.get("paymentMethod")
    )

    return {
        "method": "RULE_BASED",
        "status": "EXTRACTED",
        "data": data,
        "validationStatus": "PASSED",
        "validationErrors": [],
        "amountEvidenceStatus": "NOT_CHECKED",
        "category": category,
        "categoryMethod": "LOCAL_RULE"
    }