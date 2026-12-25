from fastapi import FastAPI
from fastapi import HTTPException
from schemas import EmailRequest, TransactionResponse
from transaction_parser import extract_transaction
from gemini_extractor import (GeminiExtraction,extract_using_gemini)
from hybrid_extractor import hybrid_extract
from rule_only_router import router as rule_only_router

app = FastAPI(title="FinPilot AI Service")
app.include_router(rule_only_router)


@app.get("/")
def root():
    return {
        "service": "FinPilot AI Service",
        "status": "Running"
    }


@app.get("/health")
def health():
    return {
        "status": "UP"
    }

@app.post(
    "/api/v1/extract",
    response_model=TransactionResponse
)
def extract(email: EmailRequest):

    transaction = extract_transaction(email)

    if transaction is None:
        raise HTTPException(
            status_code=422,
            detail="Unsupported or unrecognized transaction email"
        )

    return transaction



@app.post(
    "/api/v1/gemini/test",
    response_model=GeminiExtraction
)
def test_gemini():

    sample_email = """
    Dear Customer, INR 1250.00 was debited
    via UPI to SWIGGY on December 20, 2026
    at 12:30 PM IST.
    Available balance: INR 45000.00.
    """

    return extract_using_gemini(sample_email)






@app.post("/api/v1/extract/hybrid-test")
def hybrid_test(email: EmailRequest):
    return hybrid_extract(email)




