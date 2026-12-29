FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY *.py ./
RUN useradd --no-create-home app
USER app
# Reachable only from the other containers: no port is published.
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000"]
