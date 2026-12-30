# ADR 020: Shared API, RPC, and event schema contracts

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

The M1 foundation requires that all shared, language-neutral API contracts be defined under `contracts/` before any service code is written. Contracts cover three categories: public HTTP APIs (OpenAPI), service-to-service RPC (Protobuf), and asynchronous event schemas (JSON Schema). Without these, services cannot safely evolve or be integration-tested.

## Decision

We will create three subdirectories under `contracts/`:

### 1. `contracts/http/` — one OpenAPI specification per service
- `identity.yaml` — register, sign-in, password reset, guest phone OTP verification, JWKS/public keys, admin organiser approval, organisation member management.
- `events.yaml` — drafts/edits, publish, cancel, ticket types, staff assignment, public event listing/details.
- `booking.yaml` — place hold, checkout, order status.
- `billing.yaml` — invoices (HTML render/view), payment initiation, provider callback endpoint, refunds, deposits, payouts.
- `ticketing.yaml` — view/render tickets (HTML), scan/check-in, gate dashboard.
- `notifications.yaml` — health and delivery status.

Each file applies the shared conventions:
- Money fields: integer cents (plus `currency_code` if applicable).
- Timestamps: ISO-8601 UTC.
- Idempotency key header on endpoints that create or charge something.
- Standard error payload: `{ code: string, message: string, request_id: string }`.

### 2. `contracts/rpc/` — Protobuf service-to-service definitions
- Events → Booking: capacity update requests (refuse reduction below `sold + held`).
- Events → Identity: organiser/staff verification checks (if synchronous).
- Events → Billing: deposit clearance check (if synchronous).

All Protobuf files use the `nanoseconds` type for timestamps, `int32` for cents, and follow the project's message‑naming conventions.

### 3. `contracts/events/` — versioned JSON Schema per message
One schema per the 12 messages listed below, with a standard envelope:
- `message_id` (UUID string)
- `event_type` (string)
- `version` (integer, starts at 1)
- `occurred_at` (ISO-8601 UTC string)
- `request_id` (UUID string, optional — supports inbox deduplication)
- `aggregate_id` (string)
- `aggregate_version` (integer, optional)

Messages (with `from` → `to`):
| Message | From | To |
|---|---|---|
| `event.published` | Events | Booking, Billing, Ticketing, Notifications |
| `event.updated` | Events | Booking, Billing, Ticketing, Notifications |
| `event.cancelled` | Events | Booking, Billing, Ticketing, Notifications |
| `event.completed` | Events | Booking, Billing, Ticketing, Notifications |
| `order.created` | Booking | Billing |
| `payment.succeeded` | Billing | Booking |
| `invoice.settled` (free) | Billing | Booking |
| `order.paid` | Booking | Ticketing |
| `order.rejected` | Booking | Billing |
| `tickets.issued` | Ticketing | Booking, Notifications |
| `refund.completed` | Billing | Booking, Ticketing, Notifications |
| `message.requested` (codes, links) | Identity | Notifications |

All schemas enforce that `message_id` is unique per production run and that `occurred_at` is UTC. The envelope supports inbox deduplication (consumers record processed `message_id`s and ignore stale/out-of-order updates).

## Alternatives considered

- Define only OpenAPI HTTP specs and skip Protobuf/JSON Schema — rejected: service-to-service calls and async event consumption would have no contract, leading to integration failures.
- Use a single combined OpenAPI doc for all services — rejected: would become an unmaintainable monolith; per-service files keep ownership clear.
- Omit the `request_id` field from the event envelope — rejected: the acceptance criteria explicitly require inbox deduplication support.

## Consequences

- Positive: all six services have explicit, language-neutral contracts; new hires can understand request/response shapes without reading source code; the inbox deduplication pattern works out‑of‑the‑box; Protobuf and JSON Schema linters can be CI‑gated.
- Negative: contract files add ~80 new files to the repo; any API change requires updating multiple contract files and a coordination step; linters add CI pipeline time.
- Follow-up: M1 will add CI pipeline steps that lint OpenAPI (`spectral`), Protobuf (`buf lint`), and JSON Schema (`ajv`). M2 will import these contracts into service code generators.
