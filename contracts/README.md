# Shared Contract Conventions

All contracts in `contracts/` follow these rules. Each service spec, RPC definition, and event schema must respect them.

## 1. HTTP APIs (`contracts/http/`)

One OpenAPI 3.1 file per service:

| File | Service | Owner |
|---|---|---|
| `identity.yaml` | Identity | Java |
| `events.yaml` | Events | Go |
| `booking.yaml` | Booking | Rust |
| `billing.yaml` | Billing | Java |
| `ticketing.yaml` | Ticketing | Rust |
| `notifications.yaml` | Notifications | Go |

### Standard headers
- `X-Request-Id` — propagated on every request and response. If absent, the gateway generates one (UUID v4).
- `Idempotency-Key` — required on endpoints that create or charge something (e.g. `POST /orders`, `POST /payments`). Replay with the same key returns the original response.

### Standard error payload

```json
{
  "code": "string",
  "message": "string",
  "request_id": "string"
}
```

`code` values are service-scoped (e.g. `booking.seat_unavailable`, `billing.payment_declined`). See each service spec for the enumerated codes.

## 2. Service-to-service RPC (`contracts/rpc/`)

Protobuf 3 definitions. Conventions:

- Package name: `nafapass.<service>`.
- Timestamps: `google.protobuf.Timestamp` (UTC).
- Money: `int32`/`int64` cents, plus `string currency_code` where applicable.
- All RPCs carry a `RequestHeader` with `request_id` and `idempotency_key` (where applicable).

| File | Direction | Purpose |
|---|---|---|
| `capacity.proto` | Events → Booking | Capacity update requests; refuse reduction below `sold + held`. |
| `verification.proto` | Events → Identity | Organiser/staff verification checks. |
| `deposit.proto` | Events → Billing | Deposit clearance check before publishing. |

### RPC transport adapters (M3)

Protobuf files remain the canonical message contracts. Until gRPC transport is added:

- `capacity.proto`: Booking exposes proto3-JSON over HTTP at
  `POST /internal/rpc/capacity-check`.
- `verification.proto`: Identity exposes proto3-JSON over HTTP at
  `POST /internal/rpc/verify-staff` and `POST /internal/rpc/check-organiser-approval`.
- `deposit.proto`: Billing exposes proto3-JSON over HTTP at
  `POST /internal/rpc/check-deposit-cleared`.

Events clients use these HTTP adapters. Field names and semantics must match the Protobuf
definitions.

### Identity RPC semantics (M4)

- `CheckOrganiserApproval`: keyed by `org_id`. `approved` is true only when the
  organisation status is `approved`. `active_member` is true when the organisation has
  at least one active member. `role` is the highest active member role
  (`owner`, `organiser`, `staff`) or empty when none exists.
- `VerifyStaff`: `verified` is true only when `user_id` is an active member of an
  approved organisation `org_id`. `active_member` reflects active membership. `role`
  is that membership role.
- Unknown but well-formed IDs return `200` with false booleans and an empty role.

### Identity JWT and JWKS claims (M4)

- Issuer: `nafapass-identity` (configurable as `AUTH_ISSUER`; services may validate it).
- Algorithm: RS256 with `kid` header equal to the current key's kid.
- JWKS path: `GET /api/v1/identity/.well-known/jwks.json`. RSA keys expose `kty`, `kid`,
  `n`, `e` (base64url). During rotation the set contains the current public key plus
  every previous public key still in the overlap window.
- Session token claims: `iss`, `sub` (user UUID), `exp`, `iat`, `kind: "session"`,
  `sid` (Redis session id), optional `org_id` (UUID), optional `phone` (canonical
  E.164-ish `+254...`) when verified, optional `admin: true` for platform admins.
  Absent `admin` means non-admin.
- Guest token claims: `iss`, `sub` (canonical phone), `exp`, `iat`, `kind: "guest"`,
  `phone` (canonical), and `national_id` or `passport_number` supplied at guest
  verification. Guest tokens never carry `org_id` or `sid` and bind to exactly one
  canonical phone number plus one identity document. Identity document values are
  sensitive: Booking stores encrypted values and a keyed hash for per-person limits.
- Multi-organisation users: `POST /sign-in` accepts optional `org_id`. If present it
  must be an active membership. If absent, exactly one active membership is selected;
  zero or multiple active memberships leave `org_id` unset. Events requires `org_id`,
  so multi-organisation users must supply it.

### `message.requested` expiry convention (M4)

- `data.expires_at` is required (ISO-8601 UTC) for every `message.requested`.
  Notifications must drop messages whose `expires_at` is already past.
- Template payloads carry the code or single-use link for delivery. Services must never
  log payloads.

### Billing deposit RPC semantics (M5)

- `POST /internal/rpc/check-deposit-cleared` accepts `{event_id, request_id}` and returns
  `{cleared, state}` in proto3-JSON, matching `contracts/rpc/deposit.proto`.
- `state` is `due` when no deposit exists for the event.
- State mapping: `due` and `pending` mean not cleared; `held` means cleared; `returned`
  and `applied` mean not cleared.
- `cleared` is true only when the event deposit state is `held` and the organiser has no
  unpaid deposit shortfall.
- Free events bypass this RPC in Events and need no deposit record.

### Billing provider availability and status rules

- `GET /api/v1/billing/payment-providers` lists only configured providers.
- `GET /api/v1/billing/payments/{payment_id}` returns the current payment status. Only the
  payment owner (`owner_kind` plus `owner_subject`) or a platform admin receives `200`;
  another authenticated caller receives `403`, unknown payments return `404`, and
  unauthenticated callers receive `401`. A `failed` status means the provider confirmed
  failure; the invoice remains open so a new payment attempt can be made while the order
  is valid.
- A provider initiation timeout keeps the payment `pending` (result unknown). Repeating
  the request with the same idempotency key returns the original payment. After a
  confirmed failure, a retry uses a new idempotency key.


### Billing provider callback rules (M5)

- Endpoint: `POST /api/v1/billing/callbacks/{provider}` where `provider` is `mpesa`, `card`,
  or `fake`.
- Fake provider callback JSON body fields: `payment_ref`, `result` (`succeeded` or
  `failed`), `amount_cents`, `currency_code`, `occurred_at`.
- Fake provider header: `X-Fake-Signature` is lowercase hex HMAC-SHA256 over the UTF-8
  canonical JSON body. Canonical JSON has object keys sorted lexicographically at every
  level, compact separators (`,` and `:`), no trailing newline, and ASCII escaping.
- Signature verification uses constant-time comparison. Invalid signature triggers a
  provider status query; the callback is trusted only if that query confirms success and
  matching amount. Otherwise Billing returns `400`.
- A valid callback with wrong amount is rejected and flagged without marking anything
  paid. Billing returns `200` for valid but rejected callbacks.
- Repeated callbacks are idempotent. A callback for an unknown provider reference is
  stored and matched when the payment is saved.

### Internal RPC exposure and Billing auth (M8 hardening)

- Internal RPC JSON adapters are root paths only (`/internal/rpc/...`) for direct
  service-to-service calls. Public prefixed aliases like `/api/v1/*/internal/rpc/...`
  are removed and the gateway returns 404 for them.
- Billing `POST /payments` requires a bearer token (session or guest). It records payer
  ownership on the payment: `kind=session` with the user ID as subject, or `kind=guest`
  with the canonical phone as subject. Deposit payment creation records the session
  user ID and `kind=session`.
- Billing `POST /deposits` and `GET /deposits` require a session bearer token.
- Billing `POST /refunds` and `/refunds/admin` require an admin session bearer token.
- Billing `GET /invoices/{invoice_id}` requires either a signed link token or an admin
  session. Signed link token is lowercase hex HMAC-SHA256 over the invoice UUID string
  using `BILLING_INVOICE_LINK_HMAC_SECRET`. Non-admin authenticated callers without a
  valid link receive 403; unauthenticated callers receive 401.
- Internal RPC root paths and provider callbacks remain directly callable by internal
  services/providers; the gateway does not expose internal RPC paths.

### Billing M5 calculation rules

- Deposit formula: `max(200000, ceil(expected_gross_cents * 5 / 100))` cents in KES.
- Minimum paid ticket price: `10000` cents in KES. M5 enforces this on payment amount and
  non-zero order total.
- Cancellation fee: `500000` cents. Deposit applies actual costs plus fee; remainder is
  returned. Excess becomes organiser shortfall and blocks later paid publication.
- Platform fee: floor of 10% of gross ticket sales less ticket refunds. Duplicate-payment
  refunds do not reduce gross ticket sales.
- Payout net: `gross - refunds - fee + returned_deposit`. Payout is created only after
  `event.completed`, requires admin approval, and is blocked while refunds are open.

### Notifications semantics (M6)

#### Health, metrics, and delivery status

- The service exposes both root and prefixed probes: `GET /health/live`,
  `GET /health/ready`, `GET /metrics`, plus `/api/v1/notifications/` prefixed copies.
  Readiness checks PostgreSQL and RabbitMQ. Both probe responses use `{"status":"ok"}`.
- `GET /api/v1/notifications/deliveries/{delivery_id}` is unauthenticated lookup by an
  opaque delivery UUID. The response never includes the full recipient or message payload.
  `recipient_redacted` masks email local parts and phone numbers.
- Delivery statuses: `pending`, `sent`, `failed` (retry scheduled), `dlq`, `bounced`,
  `expired`. Delivery fields include attempts, bounce flag/reason, timestamps, expiry, and
  next attempt time.

#### Template catalog

Identity `message.requested` template names and payload fields are fixed:

| Template | Channel | Payload fields |
|---|---|---|
| `guest_otp` | sms | `code` |
| `email_verification` | email | `token`, `link` |
| `password_reset` | email | `token`, `link` |

Event-driven templates are derived from the event type:

| Template | Channel | Payload fields |
|---|---|---|
| `tickets_issued` | email or sms | `order_id`, `event_id`, `tickets`, optional `link` |
| `event_updated` | email or sms | `event_id`, `name`, `venue_name`, `starts_at`, `ends_at` |
| `event_cancelled` | email or sms | `event_id`, `reason` |
| `refund_completed` | email or sms | `refund_id`, `order_id`, `amount_cents`, `currency_code`, `reason` |

Email templates use `html/template` auto-escaping. SMS templates use `text/template`.
Raw unescaped concatenation of payload fields is not permitted.

#### Recipient resolution and guest SMS fallback

- `message.requested` uses `data.recipient`, `data.channel`, `data.template`, `data.payload`,
  and required `data.expires_at`.
- `order.paid` carries optional `data.recipient` (`email`, `phone`). Ticketing copies it
  into `tickets.issued` along with `event_id`.
- For `tickets.issued`, Notifications sends email when `recipient.email` is present.
  When email is absent and `recipient.phone` is present, Notifications sends the ticket
  link by SMS (guest fallback). With neither contact, no delivery is created.
- Notifications records ticket recipients by `event_id` and `order_id`. `event.updated`
  and `event.cancelled` notify recorded recipients for that event; `refund.completed`
  notifies the recorded recipient for that order.

#### Expiry, retry, and dead-letter rules

- `message.requested` drops an already expired message: it records status `expired` and
  never calls the provider. Event-driven messages have nullable `expires_at`.
- Deliveries are DB-backed. Temporary failures retry with exponential backoff:
  `base * 2^(attempts-1)` capped at max. Defaults: max attempts `5`, base `1000ms`,
  max delay `60000ms`, dispatch poll `200ms`.
- Permanent failures, and temporary failures that exhaust attempts, move to status `dlq`
  and publish a redacted metadata record to RabbitMQ DLQ exchange `.notifications`,
  queue `.notifications.dlq`, routing key `notifications.dlq`. DLQ records carry
  delivery/message IDs, channel, template, reason, and attempts, not recipient or payload.
- Bounce handling uses the synchronous send result returned by the email adapter. A
  bounce marks status `bounced` with reason. No provider callback endpoint is added in M6.

#### Priority and bulk throttling

- Consumers read `/events` topic exchange `.events` through two durable queues:
  `notifications.priority` bound to `message.requested`, and `notifications.bulk` bound to
  `event.*`, `tickets.issued`, and `refund.completed`.
- Priority is also deterministic in PostgreSQL: deliveries carry `priority`, and the
  dispatcher queries priority deliveries before bulk deliveries.
- Defaults: priority batch `50` per tick, bulk rate `10` per second, dispatch poll `200ms`.
  Bulk throttling never delays due priority deliveries.

#### Fake adapters and logging

- Local and test adapters are in-process fakes with hooks for temporary failure, permanent
  failure, bounce, and crash-after-send. No new service or dependency is required.
- Logs never contain OTP codes, single-use links, full email/phone, or raw payloads.

### Frontend API additions (M7)

- **Public ticket types**: `GET /api/v1/events/events/{event_id}/ticket-types` is
  unauthenticated. It returns ticket types for a published event, with `remaining`
  seats (capacity less sold and live holds) so buyers can pick tickets before holding
  them. Unknown or unpublished events return 404.
- **Per-ID limit**: events carry `per_id_limit` (integer at least 1, default 4),
  settable by an approved organiser on create and edit. Booking enforces the limit
  across all paid and pending orders for the same identity document and event, and
  returns 409 `booking.id_limit_reached` when exceeded.
- **Organiser events and staff**: `GET /api/v1/events/organiser/events`,
  `GET /api/v1/events/organiser/events/{event_id}/stats`,
  `GET /api/v1/events/events/{event_id}/staff`, and
  `DELETE /api/v1/events/events/{event_id}/staff/{user_id}` require a session bearer
  token with an `org_id` claim that owns the event. Non-owners receive 403; missing
  events receive 404.
- **Order history**: `GET /api/v1/booking/orders` requires a session bearer token and
  returns only the signed-in account's orders. Guest orders remain reachable through
  their guest token or signed ticket links.
- **Order tickets**: `GET /api/v1/ticketing/orders/{order_id}/tickets` accepts a
  session or guest bearer token that matches the buyer, or a signed order link token
  with an expiry. Invalid or expired tokens receive 401/403. While issuance is in
  progress the response status is `issuing` with an empty ticket list; issued tickets
  carry server-issued codes only.
- **Gate events**: `GET /api/v1/ticketing/gates/events` requires a session bearer token
  and lists only events in which the caller is assigned staff.
- **Admin queues**: `GET /api/v1/identity/admin/organisers` requires an admin session
  (403 otherwise) and defaults to pending organisations. `GET
  /api/v1/billing/refunds/admin` and the payout endpoints already require admin.
- **Organiser money**: `GET /api/v1/billing/events/{event_id}/money` requires a session
  bearer token whose `org_id` matches the event's organisation (403 otherwise). It
  exposes the deposit, sales totals, fees, and estimated or actual payout.
- **Signed guest links**: buyer order links are signed and expire. Tokens are never
  stored in `localStorage` or written to logs, and identity document values are never
  placed in URLs.

## 3. Asynchronous event schemas (`contracts/events/`)

One versioned JSON Schema per message. Every schema wraps its payload in a standard envelope:

```json
{
  "message_id": "uuid-v4",
  "event_type": "event.published",
  "version": 1,
  "occurred_at": "2026-12-31T12:00:00Z",
  "request_id": "uuid-v4 (optional)",
  "aggregate_id": "string",
  "aggregate_version": 42
}
```

- `message_id` — unique per publish; used by consumers for inbox deduplication.
- `aggregate_version` — ordering; consumers ignore updates older than the last one they hold.
- `occurred_at` — ISO-8601 UTC.

## 4. Validation

- OpenAPI specs must pass `spectral lint`.
- Protobuf must pass `buf lint`.
- JSON Schemas must pass `ajv compile` and sample payloads must validate.
- CI runs all three checks on every pull request.
