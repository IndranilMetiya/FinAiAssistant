from fastapi import FastAPI

app = FastAPI(title="FinPilot AI Service")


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