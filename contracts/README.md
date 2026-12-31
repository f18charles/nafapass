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
  E.164-ish `+254...`) when verified.
- Guest token claims: `iss`, `sub` (canonical phone), `exp`, `iat`, `kind: "guest"`,
  `phone` (canonical). Guest tokens never carry `org_id` or `sid` and bind to exactly
  one canonical phone number.
- Multi-organisation users: `POST /sign-in` accepts optional `org_id`. If present it
  must be an active membership. If absent, exactly one active membership is selected;
  zero or multiple active memberships leave `org_id` unset. Events requires `org_id`,
  so multi-organisation users must supply it.

### `message.requested` expiry convention (M4)

- `data.expires_at` is required (ISO-8601 UTC) for every `message.requested`.
  Notifications must drop messages whose `expires_at` is already past.
- Template payloads carry the code or single-use link for delivery. Services must never
  log payloads.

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
