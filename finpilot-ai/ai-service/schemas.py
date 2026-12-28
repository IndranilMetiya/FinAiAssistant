from pydantic import BaseModel, Field
from decimal import Decimal
from datetime import datetime
from typing import Literal


class EmailRequest(BaseModel):

    id: str

    sender: str

    subject: str

    date: str

    body: str = Field(
        min_length=1,
        max_length=50000
    )

    receivedAtEpochMillis: int | None = Field(
        default=None,
        gt=0
    )


class TransactionResponse(BaseModel):

    sourceMessageId: str

    amount: Decimal = Field(gt=0)

    currency: str

    merchant: str

    transactionDate: datetime

    transactionType: str

    paymentMethod: str

    source: str

    transactionTimeSource: Literal[
        "BANK_REPORTED",
        "EMAIL_RECEIVED",
        "DATE_ONLY",
        "UNKNOWN"
    ] = "UNKNOWN"

    # Present only when the alert states exactly one unambiguous value.
    upiId: str | None = None

    referenceNumber: str | None = None

    accountLast4: str | None = None
