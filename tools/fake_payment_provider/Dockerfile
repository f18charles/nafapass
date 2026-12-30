# Fake payment provider for local development and CI.
# Build from the repo root:
#   docker build -t nafapass-fake-payment-provider -f tools/fake_payment_provider/Dockerfile .
# Run:
#   docker run -p 8091:8091 -e FAKE_PROVIDER_CALLBACK_URL=http://host.docker.internal:8081/api/v1/billing/callbacks/fake \
#     nafapass-fake-payment-provider

FROM python:3.12-slim

WORKDIR /app

# Copy the whole tools/ directory so `python -m fake_payment_provider` resolves.
COPY tools/ ./tools/

# No runtime dependencies beyond the standard library.
ENV PYTHONUNBUFFERED=1
ENV PYTHONPATH=/app/tools
ENV FAKE_PROVIDER_PORT=8091
ENV FAKE_PROVIDER_CALLBACK_URL=http://host.docker.internal:8081/api/v1/billing/callbacks/fake

EXPOSE 8091

HEALTHCHECK --interval=5s --timeout=5s --retries=5 --start-period=10s \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:8091/health')" || exit 1

CMD ["python", "-m", "fake_payment_provider", "--port", "8091"]
