# Fake payment provider for local development and CI.
# Build from the repo root:
#   docker build -t nafapass-fake-payment-provider -f tools/fake_payment_provider/Dockerfile .
# Run:
#   docker run -p 8091:8091 -e FAKE_PROVIDER_CALLBACK_URL=http://host.docker.internal:8081/api/v1/billing/callbacks/fake \
#     nafapass-fake-payment-provider

FROM python:3.12-alpine

WORKDIR /app

RUN addgroup -S app && adduser -S -G app app

# Copy only the provider package, not the rest of tools/.
COPY --chown=app:app tools/fake_payment_provider/__init__.py tools/fake_payment_provider/__main__.py tools/fake_payment_provider/server.py ./fake_payment_provider/

# No runtime dependencies beyond the standard library.
ENV PYTHONUNBUFFERED=1
ENV PYTHONPATH=/app
ENV FAKE_PROVIDER_PORT=8091
ENV FAKE_PROVIDER_CALLBACK_URL=http://host.docker.internal:8081/api/v1/billing/callbacks/fake

USER app
EXPOSE 8091

HEALTHCHECK --interval=5s --timeout=5s --retries=5 --start-period=10s \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:8091/health')" || exit 1

CMD ["python", "-m", "fake_payment_provider", "--port", "8091"]
