# Platform Tests

Contract and end-to-end tests for the full platform.

## Run

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq
python -m pytest tests -q
```

The session fixture starts all six services and the fake payment provider on local
ports, waits for readiness, and stops them after the run:

| Component | URL |
|---|---|
| Identity | `http://127.0.0.1:8082` |
| Billing | `http://127.0.0.1:8083` |
| Events | `http://127.0.0.1:8084` |
| Booking | `http://127.0.0.1:8081` |
| Ticketing | `http://127.0.0.1:8085` |
| Notifications | `http://127.0.0.1:8086` |
| Fake payment provider | `http://127.0.0.1:8091` |

Tests reset PostgreSQL data, Redis, and RabbitMQ queues between cases. Service
artifacts are built when missing. Set `E2E_REBUILD=1` to force rebuilds, or
`E2E_USE_RUNNING=1` to reuse already-running services.

Service logs are written under the OS temporary directory in `nafapass-e2e-logs/`.

## Coverage

- `test_contracts.py`: health/metrics, request IDs, standard error envelopes, JSON RPC
  field shapes, JSON Schema validation for emitted RabbitMQ events.
- `test_thin_path.py`: approved organiser publishes a free event; guest OTP; hold and
  checkout; ticket issuance; escaped HTML ticket rendering; single-entry check-in;
  request ID propagation through outbox/broker messages.
- `test_full_flow.py`: paid event deposit, payment callback, tickets, notifications,
  completion payout, and event cancellation/refund settlement.
- `test_resilience.py`: Redis loss before confirmation, duplicate/lost callback handling,
  and outbox publish recovery.
- `test_security.py`: guest national ID limit and encrypted holder ID storage; Billing
  sensitive route auth checks.
- `test_load_scenarios.py`: runs the three `tools/load_tests/` concurrency scenarios
  against the live stack.

Run containers from repo root or `cd tools && python -m load_tests --scenario all`.
