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
from evidence_validator import verify_amount_evidence
from sms_parser import SmsRequest, extract_sms
from bank_alert_verifier import BankVerificationRequest, verify_bank_alert

logger = logging.getLogger("uvicorn.error")
router = APIRouter()
from investment_detail_router import router as investment_router
router.include_router(investment_router)
from statement_parser import router as statement_router
router.include_router(statement_router)

parser_path = Path(transaction_parser.__file__).resolve()
try:
    parser_hash = hashlib.sha256(parser_path.read_bytes()).hexdigest()
except OSError:
    parser_hash = "UNAVAILABLE"
logger.info("RULE_PARSER_LOADED: file=%s, multi_bank=%s, sha256=%s",
            parser_path, hasattr(transaction_parser, "EVENT_PATTERNS"), parser_hash)


@router.post("/api/v1/extract/rule-only", response_model=TransactionResponse)
def extract_rule_only(email: EmailRequest):
    logger.info("RULE_EXTRACTION_STARTED: body_length=%s", len(email.body))
    try:
        transaction = extract_transaction(email)
    except (ValueError, InvalidOperation) as ex:
        logger.warning("RULE_EXTRACTION_REJECTED: reason=INVALID_FORMAT, exception=%s", type(ex).__name__)
        raise HTTPException(status_code=422, detail="Invalid transaction format")
    except Exception as ex:
        logger.error("RULE_EXTRACTION_FAILED: exception=%s", type(ex).__name__)
        raise HTTPException(status_code=500, detail="Transaction extraction failed")
    if transaction is None:
        logger.info("RULE_EXTRACTION_REJECTED: reason=NO_MATCHING_RULE")
        raise HTTPException(status_code=422, detail="Unsupported transaction email")
    return transaction


@router.post("/api/v1/extract/rule-candidate")
def extract_rule_candidate(email: EmailRequest):
    transaction = extract_rule_only(email)
    evidence = verify_amount_evidence(email.body, transaction.amount)
    return build_candidate(transaction, email.body, evidence)


@router.post("/api/v1/extract/sms-candidate")
def extract_sms_candidate(sms: SmsRequest):
    transaction, evidence = extract_sms(sms)
    if transaction is None:
        raise HTTPException(status_code=422, detail="Unsupported transaction message")
    return build_candidate(transaction, sms.body, evidence)


def build_candidate(transaction, body, evidence):
    data = transaction.model_dump(mode="json")
    data["isTransaction"] = True
    data["amount"] = str(transaction.amount)
    errors = validate_transaction(data)
    if errors:
        logger.warning("RULE_VALIDATION_REJECTED: error_count=%s", len(errors))
        raise HTTPException(status_code=422, detail="Transaction validation failed")
    category = categorize_transaction(data["merchant"], body, data["paymentMethod"], data["transactionType"])
    logger.info("RULE_CANDIDATE_SUCCESS: category=%s, amount_evidence=%s", category, evidence)
    return {
        "method": "RULE_BASED", "status": "EXTRACTED", "data": data,
        "validationStatus": "PASSED", "validationErrors": [],
        "amountEvidenceStatus": evidence, "category": category, "categoryMethod": "LOCAL_RULE",
    }


@router.post("/api/v1/extract/verify-bank-alert")
def verify_bank_alert_endpoint(request: BankVerificationRequest):
    response = verify_bank_alert(request)
    logger.info("BANK_ALERT_VERIFICATION: reason=%s", response["reason"])
    return response
