from typing import TypedDict, NotRequired
from langgraph.graph import StateGraph, START, END

from schemas import EmailRequest
from transaction_parser import extract_transaction
from gemini_extractor import extract_using_gemini
from transaction_validator import validate_transaction
from evidence_validator import verify_amount_evidence
from transaction_categorizer import categorize_transaction


# 1. Define shared state
class ExtractionState(TypedDict):
    email: EmailRequest
    result: NotRequired[dict | None]


# 2. Rule-based extraction node
def rule_based_node(state: ExtractionState):

    transaction = extract_transaction(state["email"])

    if transaction is not None:
        return {
            "result": {
                "method": "RULE_BASED",
                "status": "EXTRACTED",
                "data": transaction
            }
        }

    return {"result": None}


# 3. Conditional routing
def route_after_rules(state: ExtractionState):

    if state["result"] is not None:
        return "categorize"

    return "gemini"


# 4. Gemini extraction node
def gemini_node(state: ExtractionState):

    result = extract_using_gemini(
        state["email"].body
    )

    return {
        "result": {
            "method": "GEMINI",
            "status": "REVIEW_REQUIRED",
            "data": result
        }
    }


# 5. Transaction validation node
def validation_node(state: ExtractionState):

    result = state["result"]
    data = result["data"]

    if hasattr(data, "model_dump"):
        data = data.model_dump()

    errors = validate_transaction(data)

    return {
        "result": {
            **result,
            "validationStatus": (
                "FAILED" if errors else "PASSED"
            ),
            "validationErrors": errors
        }
    }


# 6. Evidence validation node
def evidence_node(state: ExtractionState):

    result = state["result"]
    data = result["data"]

    if result["validationStatus"] != "PASSED":
        return {
            "result": {
                **result,
                "amountEvidenceStatus": "NOT_CHECKED"
            }
        }

    if hasattr(data, "model_dump"):
        data = data.model_dump()

    evidence_status = verify_amount_evidence(
        state["email"].body,
        data["amount"]
    )

    return {
        "result": {
            **result,
            "amountEvidenceStatus": evidence_status
        }
    }


# 7. Categorization node
def categorization_node(state: ExtractionState):

    result = state["result"]
    data = result["data"]

    if result["method"] == "GEMINI":

        if (
            result.get("validationStatus") != "PASSED"
            or result.get("amountEvidenceStatus") != "MATCHED"
        ):
            return {
                "result": {
                    **result,
                    "category": "UNCATEGORIZED",
                    "categoryMethod": "SKIPPED"
                }
            }

    if hasattr(data, "model_dump"):
        data = data.model_dump()

    category = categorize_transaction(
        merchant=data.get("merchant"),
        email_body=state["email"].body,
        payment_method=data.get("paymentMethod")
    )

    if category == "UNCATEGORIZED":
        category_method = "UNCLASSIFIED"

    elif category in ["TRANSFER", "SELF_TRANSFER"]:
        category_method = "TRANSFER_RULE"

    else:
        category_method = "MERCHANT_RULE"

    return {
        "result": {
            **result,
            "category": category,
            "categoryMethod": category_method
        }
    }


# 8. Initialize graph
builder = StateGraph(ExtractionState)


# 9. Register nodes
builder.add_node("rule_based", rule_based_node)
builder.add_node("gemini", gemini_node)
builder.add_node("validation", validation_node)
builder.add_node("evidence", evidence_node)
builder.add_node("categorize", categorization_node)


# 10. Starting point
builder.add_edge(START, "rule_based")


# 11. Conditional routing
builder.add_conditional_edges(
    "rule_based",
    route_after_rules,
    {
        "categorize": "categorize",
        "gemini": "gemini"
    }
)


# 12. Define workflow edges
builder.add_edge("gemini", "validation")
builder.add_edge("validation", "evidence")
builder.add_edge("evidence", "categorize")
builder.add_edge("categorize", END)


# 13. Compile graph
workflow = builder.compile()


# 14. Execute graph
def hybrid_extract(email: EmailRequest):

    final_state = workflow.invoke({
        "email": email
    })

    return final_state["result"]