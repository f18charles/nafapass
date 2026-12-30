# ADR 023: Python fake payment provider and load testing harness

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

Billing development and tests need a controllable fake payment provider that simulates M-Pesa/card behaviour, including the full matrix of edge cases in the design document (duplicates, lost callbacks, forged signatures, wrong amounts, out-of-order delivery, timeouts, refund failures). Separately, concurrency invariants (no overselling, single entry) require a repeatable load testing harness.

## Decision

We will add two stdlib-only Python tools under `tools/`:

1. **`tools/fake_payment_provider/`** — a threaded HTTP server simulating a payment provider:
   - `POST /v1/payments` — creates a pending payment; webhook fires to the configured callback URL after a configurable delay.
   - Per-request modes: `success`, `fail`, `duplicate` (N identical callbacks), `delayed`, `lost` (no callback; reconciliation needed), `forged` (wrong HMAC signature), `wrong_amount`, `early` (callback fires before caller saves the request), plus `slow_response_ms` for timeout simulation.
   - `POST /v1/refunds` — returns `completed` or `failed` (closed/changed account) per `mode`.
   - `GET /v1/payments/{ref}/status` — status query for reconciliation.
   - Webhooks are HMAC-SHA256 signed (`X-Fake-Signature` header) with a configurable secret.
   - Runs standalone (`python -m fake_payment_provider`) and via a Docker Compose profile (`tools`).
   - Stdlib only: no runtime dependencies.

2. **`tools/load_tests/`** — a small concurrency harness with three pre-built scenarios:
   - `booking500` — 500 parallel buyers, 50 seats; asserts exactly 50 hold successes (no overselling).
   - `ticket20` — 20 gates scan the same code; asserts exactly 1 admission (single entry).
   - `notif_storm` — thousands of cancellation notices alongside priority OTPs; asserts OTP p99 < bulk p99 (priority queue works).
   - Reports pass/fail assertions, latency percentiles (p50/p90/p99/min/max), and error distributions.
   - CLI: `python -m load_tests --scenario <name|all> --base-url <url> [--json]`.

## Alternatives considered

- Use `httpbin`/`wiremock` for the fake provider — rejected: not configurable enough for the specific edge-case matrix (forged signatures, wrong amounts, out-of-order delivery, refund failures).
- Use `k6`/`locust` for load testing — rejected: adds external tool dependencies; a stdlib harness with `concurrent.futures` is sufficient for M1 and has zero install friction.

## Consequences

- Positive: all 7 configurable failure/replay/delay modes are controllable per request; load tests run from CLI with documented usage; no new runtime dependencies (stdlib only).
- Negative: harness is not as feature-rich as `locust`; scenarios are pre-built (custom scenarios require editing `scenarios.py`).
- Follow-up: M2 will add service-specific Dockerfiles and extend `tools/load_tests/` with real service URLs; M8 will add formal load test targets.
