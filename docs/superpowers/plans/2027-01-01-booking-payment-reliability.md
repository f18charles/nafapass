# Booking-to-Payment Reliability Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the four reliability defects tracked in issue #106 across Billing, Booking, and Ticketing.

**Architecture:** Move Billing event handling into a separate transactional bean and add bounded retry with dead-letter routing. Guard late Booking payments with per-ID and active-hold checks. Persist a client-generated provider reference before payment initiation so timeouts remain queryable. Add bounded retries and dead-letter queues to Booking, Ticketing, and Billing consumers using environment-configurable names and a default five attempts.

**Tech Stack:** Rust (Booking, Ticketing), Java 21 Spring Boot (Billing), PostgreSQL, Redis, RabbitMQ, Python fake payment provider, JUnit 5/Mockito, Rust integration tests.

**Spec:** `https://github.com/f18charles/nafapass/issues/106`, `docs/design/03-booking.md`, `docs/design/04-billing.md`, `docs/adr/007-rabbitmq-outbox-inbox.md`, `contracts/events/order.rejected.json`.

## Global Constraints

- Change contract only with approval. `order.rejected` reason remains `no_seats` or `event_cancelled`.
- Money stays integer cents. Times stay in UTC.
- Inbox write and domain change share one transaction.
- Consumers tolerate repeated and out-of-order messages.
- No secrets or real personal data in code, tests, or logs.
- Add tests for new behavior and failure cases.
- Done means tests and linters pass and docs are updated.
- One branch per issue; Conventional Commits; no force-push.

## Review Focus

- Billing handler failure must roll back inbox; redelivery must succeed; exhausted messages must land in DLQ.
- Late Booking payment must not exceed `per_id_limit` or consume seats held by another buyer.
- Payment provider timeout after acceptance must remain queryable by persisted reference; duplicate initiation with same reference must not create second provider charge.
- Booking and Ticketing malformed messages and permanently failing handlers must stop retrying and reach DLQ.
- Billing malformed and permanently failing messages must reach DLQ without infinite loops.

---

### Task 1: Billing transactional consumer with bounded retry and DLQ

**Files:**
- Create: `services/billing/src/main/java/ticketing/billing/app/BillingEventProcessor.java`
- Modify: `services/billing/src/main/java/ticketing/billing/app/BillingEventsConsumer.java`
- Modify: `services/billing/src/main/java/ticketing/billing/config/BillingProperties.java`
- Modify: `services/billing/src/main/java/ticketing/billing/config/RabbitConfig.java`
- Modify: `services/billing/src/main/resources/application.yaml`
- Modify: `services/billing/.env.example`
- Modify: `services/billing/README.md`
- Test: `services/billing/src/test/java/ticketing/billing/BillingConsumerReliabilityTests.java`

**Interfaces:**
- `BillingEventProcessor.handleEnvelope(JsonNode envelope)` is public and `@Transactional`.
- `BillingEventsConsumer.onMessage(Message message)` routes parse or handler failures to retry or DLQ.
- `BillingProperties` adds `rabbitmqDlqExchange` default `.billing`, `rabbitmqDlqQueue` default `.billing.dlq`, `rabbitmqDlqRoutingKey` default `billing.dlq`, `consumerMaxAttempts` default `5`.

- [ ] **Step 1: Write failing consumer reliability tests**

Create `BillingConsumerReliabilityTests` with `billing.consumer-enabled=false` and RabbitMQ available. Cover:
1. Handler failure rolls back inbox and publishes a retry message with `x-retry-count = 1`; redelivery after failure clears succeeds and writes one invoice plus one inbox row. Failure is injected once with a PostgreSQL trigger using a non-transactional sequence so only the first invoice insert raises.
2. Permanent handler failure (invalid `order.created` UUID) publishes retry messages until the fifth attempt, then publishes one DLQ message with `x-attempts = 5` and leaves inbox empty.
3. Malformed JSON publishes directly to DLQ with `x-attempts = 1` and `x-error = malformed_payload`.

- [ ] **Step 2: Run tests to verify RED**

Run: `cd services/billing && ./mvnw -q -Dtest=BillingConsumerReliabilityTests test`
Expected: FAIL because consumer has no retry/DLQ behavior and current inbox commits before handler work.

- [ ] **Step 3: Implement transaction boundary and retry/DLQ**

Move envelope handling into `BillingEventProcessor` with `@Transactional`. Consumer parses `Message`, calls processor through injected bean, and on RuntimeException republishes with incremented `x-retry-count` or dead-letters at `consumerMaxAttempts`. Malformed JSON dead-letters immediately. Declare DLQ topic exchange, queue, and binding from properties. Update `application.yaml`, `.env.example`, and Billing README.

- [ ] **Step 4: Run Billing tests**

Run: `cd services/billing && ./mvnw verify`
Expected: PASS all Billing tests.

- [ ] **Step 5: Commit**

```bash
git add services/billing
git commit -m "fix(billing): make event handling transactional with bounded retry"
```

---

### Task 2: Guard late Booking payments against limit and active holds

**Files:**
- Modify: `services/booking/src/app/confirm_payment.rs`
- Modify: `services/booking/tests/integration.rs`
- Modify: `docs/design_document.md`

**Interfaces:**
- `confirm_payment::handle_payment_succeeded` remains unchanged to callers.
- Late order means order status `expired`, or `pending` with `expires_at <= now()`.
- Late order refused for limit or active hold returns `ConfirmOutcome::Rejected` and emits `order.rejected` with reason `no_seats`.

- [ ] **Step 1: Write failing integration tests**

Add to `services/booking/tests/integration.rs`:
1. `late_payment_rejects_when_other_buyer_holds_seat`: capacity 1; buyer A holds and checks out, order expires; buyer B places active hold; paying expired A returns `Rejected`, `sold` stays 0, `order.rejected` reason is `no_seats`, B hold remains active.
2. `late_payment_rejects_when_per_id_limit_exceeded`: set event `per_id_limit = 1`; buyer A expires order A, checks out and pays order B; paying expired A returns `Rejected`, `sold` stays 1, `order.rejected` emitted.

- [ ] **Step 2: Run tests to verify RED**

Run: `cd services/booking && cargo test --test integration late_payment_rejects -- --nocapture`
Expected: FAIL because expired orders currently transition to `paid`.

- [ ] **Step 3: Implement late-payment guards**

Extend `OrderRow` with `holder_id_hash` and DB-computed `expired_by_time`. On late orders, before inventory sale, check per-ID quantity using the same paid/active-pending rule as checkout and check active Redis held counts excluding current order's own remaining hold. On limit or hold violation set rejection with reason `no_seats`; do not update inventory. Redis unavailability returns internal error so message retries. Update design doc line about late payment behavior.

- [ ] **Step 4: Run Booking tests and linters**

Run: `cd services/booking && cargo test --workspace && cargo clippy --workspace -- -D warnings && cargo fmt --check`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add services/booking docs/design_document.md
git commit -m "fix(booking): guard late payments against limits and active holds"
```

---

### Task 3: Make Billing payment initiation recoverable by client reference

**Files:**
- Modify: `services/billing/src/main/java/ticketing/billing/adapter/provider/PaymentProvider.java`
- Modify: `services/billing/src/main/java/ticketing/billing/adapter/provider/FakePaymentProvider.java`
- Modify: `services/billing/src/main/java/ticketing/billing/adapter/provider/CardPaymentProvider.java`
- Modify: `services/billing/src/main/java/ticketing/billing/adapter/provider/MpesaPaymentProvider.java`
- Modify: `services/billing/src/main/java/ticketing/billing/app/StartPayment.java`
- Modify: `services/billing/src/main/java/ticketing/billing/app/DepositService.java`
- Modify: `tools/fake_payment_provider/server.py`
- Modify: `tools/README.md`
- Modify: `services/billing/README.md`
- Test: `services/billing/src/test/java/ticketing/billing/StartPaymentTimeoutTests.java`
- Test: `services/billing/src/test/java/ticketing/billing/DepositServiceTimeoutTests.java`
- Test: `services/billing/src/test/java/ticketing/billing/FakePaymentProviderContractTests.java`

**Interfaces:**
- `PaymentProvider.initiatePayment(long amountCents, String currencyCode, String phone, String callbackUrl, String clientReference)`.
- Fake provider request accepts optional `client_reference`, uses it as `payment_ref`, and returns existing payment when same reference repeats.
- `Payment.providerRef` is set to `payment.getId().toString()` before provider call.

- [ ] **Step 1: Write failing timeout and provider tests**

1. Update `StartPaymentTimeoutTests` to assert timeout keeps payment pending with non-null `providerRef` equal to client reference passed to provider.
2. Add `DepositServiceTimeoutTests` with same assertion for deposits.
3. Extend `FakePaymentProviderContractTests` to assert client reference is used as provider ref, repeated initiation with same reference returns same ref and one payment record, and after a simulated slow response timeout status query by client reference still returns the accepted payment.

- [ ] **Step 2: Run tests to verify RED**

Run: `cd services/billing && ./mvnw -q -Dtest=StartPaymentTimeoutTests,DepositServiceTimeoutTests,FakePaymentProviderContractTests test`
Expected: FAIL because provider interface has no client reference and timeout leaves `providerRef` null.

- [ ] **Step 3: Implement client reference flow**

Set and save payment `providerRef` to payment UUID before `initiatePayment`. Pass reference into provider. Fake provider accepts `client_reference`, uses it as `payment_ref`, deduplicates repeated references, and adds configurable `default_slow_response_ms` with response delay after accepting payment. Update provider stubs and docs.

- [ ] **Step 4: Run Billing tests**

Run: `cd services/billing && ./mvnw verify`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add services/billing tools/fake_payment_provider tools/README.md
git commit -m "fix(billing): persist provider reference before payment initiation"
```

---

### Task 4: Add bounded retry and DLQ to Booking and Ticketing consumers

**Files:**
- Modify: `services/booking/src/config.rs`
- Modify: `services/booking/src/adapters/broker.rs`
- Modify: `services/booking/src/main.rs`
- Modify: `services/booking/tests/common/mod.rs`
- Modify: `services/booking/tests/integration.rs`
- Modify: `services/booking/.env.example`
- Modify: `services/booking/README.md`
- Modify: `services/ticketing/src/config.rs`
- Modify: `services/ticketing/src/adapters/broker.rs`
- Modify: `services/ticketing/src/main.rs`
- Modify: `services/ticketing/tests/common/mod.rs`
- Modify: `services/ticketing/tests/integration.rs`
- Modify: `services/ticketing/.env.example`
- Modify: `services/ticketing/README.md`

**Interfaces:**
- Both configs add `rabbitmq_dlq_exchange`, `rabbitmq_dlq_queue`, `rabbitmq_dlq_routing_key`, `rabbitmq_max_attempts` default 5, env vars `RABBITMQ_DLQ_EXCHANGE`, `RABBITMQ_DLQ_QUEUE`, `RABBITMQ_DLQ_ROUTING_KEY`, `RABBITMQ_MAX_ATTEMPTS`.
- Defaults: Booking `.booking`, `.booking.dlq`, `booking.dlq`; Ticketing `.ticketing`, `.ticketing.dlq`, `ticketing.dlq`.
- Both broker modules declare DLQ exchange, queue, binding and publish exhausted or malformed messages to DLQ with `x-attempts` and `x-error`.

- [ ] **Step 1: Write failing integration tests**

Add to both `services/booking/tests/integration.rs` and `services/ticketing/tests/integration.rs`:
1. `malformed_message_is_dead_lettered`: publish invalid JSON bytes to consumer queue, run consumer, assert DLQ receives original body with `x-attempts = 1` and `x-error = malformed_envelope`.
2. `permanent_handler_failure_is_dead_lettered_after_max_attempts`: publish valid envelope with invalid data (Booking `payment.succeeded` missing order_id; Ticketing `order.paid` empty data), run consumer, assert DLQ receives message with `x-attempts = 5` and consumer queue is empty.

- [ ] **Step 2: Run tests to verify RED**

Run: `cd services/booking && cargo test --test integration dead_lettered -- --nocapture`
Run: `cd services/ticketing && cargo test --test integration dead_lettered -- --nocapture`
Expected: FAIL because consumers retry forever and do not declare DLQ.

- [ ] **Step 3: Implement retry header and DLQ routing**

Add topology struct and DLQ declaration. Count retries with `x-retry-count` header; republish failed deliveries to original queue with incremented header, dead-letter at max attempts. Dead-letter malformed envelope bytes immediately. Config env defaults and validation updated. Update `.env.example` and READMEs.

- [ ] **Step 4: Run Rust tests and linters**

Run: `cd services/booking && cargo test --workspace && cargo clippy --workspace -- -D warnings && cargo fmt --check`
Run: `cd services/ticketing && cargo test --workspace && cargo clippy --workspace -- -D warnings && cargo fmt --check`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add services/booking services/ticketing
git commit -m "fix(broker): bound consumer retries and dead-letter failures"
```

---

## Final Checks

- [ ] Run repository hygiene and contract checks: `python tools/ci/validate_contracts.py` and `python tools/ci/check_hygiene.py`
- [ ] Run affected service suites: Billing `./mvnw verify`, Booking and Ticketing `cargo test --workspace`, clippy, fmt.
- [ ] Review branch diff for accidental unrelated changes.
- [ ] Push branch and open PR linking issue #106.
