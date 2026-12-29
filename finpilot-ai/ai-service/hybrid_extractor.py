from typing import TypedDict, NotRequired
from langgraph.graph import StateGraph, START, END

from schemas import EmailRequest
from transaction_parser import extract_transaction
from gemini_extractor import extract_using_gemini
from transaction_validator import validate_transaction
from evidence_validator import verify_amount_evidence
from transaction_categorizer import categorize_transaction


class ExtractionState(TypedDict):
    email: EmailRequest
    result: NotRequired[dict | None]


def rule_based_node(state: ExtractionState):
    transaction = extract_transaction(state["email"])
    if transaction is None:
        return {"result": None}
    data = transaction.model_dump(mode="json")
    data.update({"isTransaction": True, "amount": str(transaction.amount)})
    return {"result": {"method": "RULE_BASED", "status": "EXTRACTED", "data": data}}


def route_after_rules(state: ExtractionState):
    return "validation" if state.get("result") is not None else "gemini"


def gemini_node(state: ExtractionState):
    result = extract_using_gemini(state["email"].body)
    data = result.model_dump(mode="json")
    data["sourceMessageId"] = state["email"].id
    data["source"] = "GMAIL"
    data["transactionTimeSource"] = "UNKNOWN"
    return {"result": {"method": "GEMINI", "status": "REVIEW_REQUIRED", "data": data}}


def validation_node(state: ExtractionState):
    result = state["result"]
    errors = validate_transaction(result["data"])
    return {"result": {**result, "validationStatus": "FAILED" if errors else "PASSED", "validationErrors": errors}}


def evidence_node(state: ExtractionState):
    result = state["result"]
    evidence = (
        verify_amount_evidence(state["email"].body, result["data"]["amount"])
        if result["validationStatus"] == "PASSED" else "NOT_CHECKED"
    )
    return {"result": {**result, "amountEvidenceStatus": evidence}}


def categorization_node(state: ExtractionState):
    result = state["result"]
    data = result["data"]
    if result["validationStatus"] != "PASSED" or (
        result["method"] == "GEMINI" and result["amountEvidenceStatus"] != "MATCHED"
    ):
        return {"result": {**result, "category": "UNCATEGORIZED", "categoryMethod": "SKIPPED"}}
    category = categorize_transaction(data.get("merchant"), state["email"].body,
                                       data.get("paymentMethod"), data.get("transactionType"))
    method = "UNCLASSIFIED" if category == "UNCATEGORIZED" else "LOCAL_RULE"
    return {"result": {**result, "category": category, "categoryMethod": method}}


builder = StateGraph(ExtractionState)
builder.add_node("rule_based", rule_based_node)
builder.add_node("gemini", gemini_node)
builder.add_node("validation", validation_node)
builder.add_node("evidence", evidence_node)
builder.add_node("categorize", categorization_node)
builder.add_edge(START, "rule_based")
builder.add_conditional_edges("rule_based", route_after_rules, {"validation": "validation", "gemini": "gemini"})
builder.add_edge("gemini", "validation")
builder.add_edge("validation", "evidence")
builder.add_edge("evidence", "categorize")
builder.add_edge("categorize", END)
workflow = builder.compile()


def hybrid_extract(email: EmailRequest):
    # Existing test route only. The real Gmail import still calls rule-candidate.
    return workflow.invoke({"email": email})["result"]
