# M6 Notifications Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver the Go Notifications worker service, dispatch reliability, and tests for issues #34-#36.

**Architecture:** Go 1.22 worker in `services/notifications`, PostgreSQL schema `notifications`, RabbitMQ consumer queues for priority and bulk traffic, DB-backed deliveries with retry/backoff/DLQ, in-process fake email/SMS adapters, and HTTP health/metrics/delivery-status endpoints.

**Tech Stack:** Go, pgx, amqp091-go, Prometheus client, `html/template`, `text/template`, PostgreSQL, RabbitMQ, JUnit-style Go tests.

**Spec:** `docs/design_document.md` section 6, `docs/design/07-notifications.md`, `docs/platform-conventions.md`, `contracts/http/notifications.yaml`, `contracts/events/*.json`, ADRs 007, 015, 021, 023, 025.

## Global Constraints

- Notifications owns only schema `notifications`; no cross-service database access.
- Times are UTC. Message IDs and inbox give idempotency; tolerate repeats and out-of-order.
- Never log OTP codes, single-use links, full email/phone, or raw payloads.
- Expired one-time codes are never sent. OTPs use priority handling.
- Bulk cancellation storms are throttled without blocking OTP priority.
- Change contracts first. One branch per issue. Conventional Commits. No force-push or history rewrite.
- Tests and linters must pass; report what ran and what did not.

---

### Task 1: `feat/m6-contracts`

**Files:** `contracts/http/notifications.yaml`, `contracts/README.md`, `contracts/events/order.paid.json`, `contracts/events/tickets.issued.json`, `services/booking/src/app/checkout.rs`, `services/booking/src/app/confirm_payment.rs`, `services/ticketing/src/app/issue_tickets.rs`, Ticketing tests.

- [ ] Update Notifications contract with root/prefixed health and metrics, delivery status fields, and public redacted visibility.
- [ ] Extend event contracts for buyer recipient contact and ticket event id.
- [ ] Document template catalog, expiry, retry/DLQ, priority/throttle, fakes, bounce, and escaping rules.
- [ ] Wire recipient fields through Booking and Ticketing producers.
- [ ] Validate contracts and run affected tests. Commit and PR.

### Task 2: Issue #34 `feat/notifications-scaffold`

**Files:** `services/notifications/go.mod`, `go.sum`, `README.md`, `.env.example`, `Dockerfile`, `cmd/worker/main.go`, `internal/config`, `internal/domain`, `internal/templates`, `internal/adapters/{postgres,broker,email,sms}`, `internal/transport/http`, `migrations/`, tests.

- [ ] Add failing scaffold tests for config, templates, health/ready/metrics, delivery status, migrations.
- [ ] Implement config, schema migrations, domain types, template rendering, adapters, HTTP endpoints, and worker entrypoint.
- [ ] Run `go test ./...`, `go vet ./...`, `gofmt -l .`, contract validation, and hygiene checks. Commit and PR with `Closes #34`.

### Task 3: Issue #35 `feat/notifications-dispatch`

**Files:** `internal/app/dispatch.go`, `internal/app/retry.go`, `internal/adapters/broker/*`, `internal/adapters/postgres/*`, `internal/domain/*`, templates, tests, docs.

- [ ] Add failing tests for duplicate messages, retry backoff, permanent DLQ, expiry, redaction/logs, priority throttling, bounce, and guest SMS fallback.
- [ ] Implement inbox dedup, recipient resolution, expiry drops, dispatch, retry, DLQ, priority/bulk queues, bulk throttle, bounce handling, and safe logging.
- [ ] Update `README.md`, `.env.example`, and `AGENTS.md` phase/commands.
- [ ] Run tests/vet/gofmt, contract validation, hygiene. Commit and PR with `Closes #35`.

### Task 4: Issue #36 `feat/notifications-tests`

**Files:** `services/notifications/tests/**`, unit tests, docs.

- [ ] Fill required and edge test matrix from issue #36: duplicate, retry growth, permanent DLQ, expired OTP, log redaction, crash-after-send duplicate safety, guest SMS fallback, bounce, cancellation storm throttling, template escaping.
- [ ] Run full Notifications checks, contract validation, hygiene, and update docs if needed.
- [ ] Commit and PR with `Closes #36`. Stop and report.
