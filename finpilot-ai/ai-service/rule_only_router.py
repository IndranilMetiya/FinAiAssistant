import hashlib
import logging

from pathlib import Path
from decimal import InvalidOperation

from fastapi import APIRouter, HTTPException

import transaction_parser

from schemas import EmailRequest, TransactionResponse
from transaction_parser import extract_transaction
from transaction_validator import validate_transaction
from transaction_categorizer import categorize_transaction


logger = logging.getLogger("uvicorn.error")

router = APIRouter()


# 1. Verify loaded parser during application startup

parser_path = Path(transaction_parser.__file__).resolve()

try:

    parser_hash = hashlib.sha256(
        parser_path.read_bytes()
    ).hexdigest()

except OSError:

    parser_hash = "UNAVAILABLE"


logger.info(
    "RULE_PARSER_LOADED: file=%s, multi_bank=%s, sha256=%s",
    parser_path,
    hasattr(transaction_parser, "EVENT_PATTERNS"),
    parser_hash
)


# 2. Local rule-only extraction

@router.post(
    "/api/v1/extract/rule-only",
    response_model=TransactionResponse
)
def extract_rule_only(email: EmailRequest):

    logger.info(
        "RULE_EXTRACTION_STARTED: body_length=%s",
        len(email.body)
    )

    try:

        transaction = extract_transaction(email)

    except (ValueError, InvalidOperation) as ex:

        logger.warning(
            "RULE_EXTRACTION_REJECTED: "
            "reason=INVALID_FORMAT, exception=%s",
            type(ex).__name__
        )

        raise HTTPException(

            status_code=422,

            detail="Invalid transaction format"
        )

    except Exception as ex:

        logger.error(
            "RULE_EXTRACTION_FAILED: exception=%s",
            type(ex).__name__
        )

        raise HTTPException(

            status_code=500,

            detail="Transaction extraction failed"
        )

    if transaction is None:

        logger.info(
            "RULE_EXTRACTION_REJECTED: "
            "reason=NO_MATCHING_RULE"
        )

        raise HTTPException(

            status_code=422,

            detail="Unsupported transaction email"
        )

    logger.info(
        "RULE_EXTRACTION_SUCCESS: "
        "transaction_type=%s, payment_method=%s",

        transaction.transactionType,

        transaction.paymentMethod
    )

    return transaction


# 3. Candidate extraction with validation and categorization

@router.post("/api/v1/extract/rule-candidate")
def extract_rule_candidate(email: EmailRequest):

    logger.info("RULE_CANDIDATE_STARTED")

    transaction = extract_rule_only(email)

    data = transaction.model_dump(mode="json")

    data["isTransaction"] = True

    data["amount"] = str(transaction.amount)


    # Validate extracted information

    errors = validate_transaction(data)

    if errors:

        logger.warning(
            "RULE_VALIDATION_REJECTED: error_count=%s",
            len(errors)
        )

        raise HTTPException(

            status_code=422,

            detail="Transaction validation failed"
        )

    logger.info("RULE_VALIDATION_PASSED")


    # Categorize transaction

    category = categorize_transaction(

        merchant=data.get("merchant"),

        email_body=email.body,

        payment_method=data.get("paymentMethod")
    )


    logger.info(
        "RULE_CANDIDATE_SUCCESS: category=%s",
        category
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