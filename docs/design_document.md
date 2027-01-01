# Event ticketing: service design documents

Draft, 30 December 2026

## Shared rules

**Repository**

```
ticketing/
  contracts/
    http/        one OpenAPI file per service (public API)
    rpc/         Protobuf for service-to-service calls
    events/      one versioned JSON schema per message
  services/      identity, events, booking, billing, ticketing, notifications
  infra/         compose.yaml, gateway routes, database and broker setup
  tools/         Python: CI scripts, load tests, fake payment provider
  tests/         contract and end-to-end tests
  .github/workflows/
```

Every service has a `README.md` (how to run it), `.env.example` (settings without secrets), `Dockerfile` and `migrations/`.

**Rules for all services**

- One database schema and database user per service. No reading another service’s tables.
- Money is an integer in cents. Times are stored in UTC.
- Messages go through an `outbox` table, written in the same transaction as the change.
- Delivery can repeat or arrive out of order. Each consumer records processed message IDs in an `inbox` table, and ignores updates older than what it holds.
- Requests that create or charge something accept an idempotency key.
- Errors use one shape: `code`, `message`, `request_id`.
- Every service exposes `/health/live`, `/health/ready` and metrics, and passes a request ID along.
- Test levels: unit (no I/O), integration (real PostgreSQL, Redis, RabbitMQ in containers), contract.

**Messages**

| Message | From | To |
| --- | --- | --- |
| `event.published`, `event.updated`, `event.cancelled`, `event.completed` | Events | Booking, Billing, Ticketing, Notifications |
| `order.created` | Booking | Billing |
| `payment.succeeded`, `invoice.settled` (free) | Billing | Booking |
| `order.paid` | Booking | Ticketing |
| `order.rejected` (paid, but no seats or event cancelled) | Booking | Billing |
| `tickets.issued` | Ticketing | Booking, Notifications |
| `refund.completed` | Billing | Booking, Ticketing, Notifications |
| `message.requested` (codes, links) | Identity | Notifications |

## 1. Booking service (Rust)

Owns `orders`, `order_items`, `inventory` (ticket type, capacity, sold, price, on sale) and `booking_events`. Holds live in Redis.

```
services/booking/
  Cargo.toml                 dependencies
  src/
    main.rs                  load config, connect, start server and workers
    config.rs                typed settings; fail at startup if missing
    error.rs                 error types and their HTTP codes
    domain/
      order.rs               order states and allowed transitions
      hold.rs                hold, expiry, per-person limits
      inventory.rs           availability rules
    app/
      place_hold.rs          verify token, check limits, reserve seats
      checkout.rs            turn a live hold into an order
      confirm_payment.rs     add to sold or reject
      expire_orders.rs       release unpaid orders
      cancel_event.rs        stop sales, release holds
    adapters/
      postgres.rs            queries and transactions
      redis_holds.rs         calls to the Lua scripts
      lua/hold.lua           purge expired, check and hold atomically
      lua/release.lua        release once, safe to repeat
      broker.rs              publish outbox, consume with inbox
    transport/
      http.rs                holds, checkout, order status
      rpc.rs                 capacity changes requested by Events
      auth.rs                verify session and guest tokens
  migrations/                tables above plus outbox, inbox
  tests/                     hold, checkout, payment, concurrency
```

**Tests**

- 500 parallel buyers for 50 seats: exactly 50 are held, the rest get *sold out*.
- The same checkout sent twice creates one order.
- An expired hold frees its seats once, even if release runs twice.
- A repeated `payment.succeeded` adds to `sold` once.
- Payment after expiry is honoured only while seats remain unheld and within the per-ID limit; otherwise `order.rejected`.
- A multi-type order holds every type or none.
- Restart between saving the order and publishing: the message is still sent.

**Edge cases**

| Case | Expected behaviour |
| --- | --- |
| Redis loses all holds | The final `sold + qty <= capacity` update still prevents overselling |
| Redis is down | Refuse new holds; do not sell without them |
| Hold expires while checkout is running | One atomic check decides; no order without a live hold |
| One person holds from several tabs | One active hold per phone and ID per event |
| Price changes after the hold | The buyer pays the price captured with the hold |
| Capacity reduced below sold plus held | Refuse the change |
| Event cancelled while paying | Reject the order and refund |
| Quantity zero, negative or over the limit | Reject |
| Ticket type from another event | Reject |
| Guest has no national ID | Accept a passport number |

## 2. Ticketing and entry service (Rust)

Owns `tickets`, `check_ins`, and its own copies of event details, staff and order lines.

```
services/ticketing/
  Cargo.toml
  src/
    main.rs, config.rs, error.rs
    domain/
      ticket.rs              valid, used, void
      code.rs                12 random characters, no look-alikes
      admission.rs           decide admitted, used or invalid
    app/
      issue_tickets.rs       one ticket per seat, once
      check_in.rs            validate and mark used in one update
      void_tickets.rs        on refund or cancellation
      render_document.rs     fill template for a permitted viewer
    adapters/
      postgres.rs, broker.rs, qr.rs
    transport/
      http.rs                view tickets, scan, gate dashboard
      auth.rs                buyer link and staff checks
  templates/ticket_v1.html
  migrations/
  tests/                     issuing, check_in, concurrency, rendering
```

Tickets need a unique `(order_id, ticket_type_id, seat_no)` so a repeat cannot issue extras.

**Tests**

- `order.paid` delivered twice issues the same number of tickets as once.
- Twenty gates scan one code together: one *admitted*.
- A void, unknown or other-event code is refused and logged.
- Unassigned staff cannot check in.
- A retry of the same scan request returns the original result, not *already used*.
- Names containing HTML are shown as text.

**Edge cases**

| Case | Expected behaviour |
| --- | --- |
| Screenshot shared with a friend | First scan enters; second sees the time of first use |
| Code typed in lower case or with spaces | Normalise, then check |
| Repeated wrong guesses | Rate limit and record |
| Refund requested after entry | Flag for an admin |
| Cancellation arrives before `order.paid` | Remember it; issue nothing valid |
| Code collision | Unique constraint; generate again |
| Venue network fails | Version one cannot admit; agree a manual fallback per ADR 018 |
| Venue or time changes | Documents show the new details |

## 3. Billing service (Java)

Owns `invoices`, `payments`, `refunds`, `payouts`, `deposits`.

**Deposit rule (accepted, ADR 015)**

- Before publishing a paid event, the organiser pays a refundable deposit: 5% of expected gross at capacity, minimum KES 2,000 (200,000 cents).
- Successful event: the deposit is returned with the payout. The payout is gross ticket sales less refunds and a 10% platform fee. The organiser bears the fee (ADR 024).
- Cancelled event: buyers are refunded in full and the payout is cancelled. The deposit pays actual transaction costs (payment, refund, and notification fees) and a flat cancellation fee of KES 5,000 (500,000 cents); the remainder is returned.
- If costs exceed the deposit, the organiser owes the difference, invoiced by Billing and payable within 14 days, and cannot publish again until it is paid.
- Free events need no deposit. Paid ticket prices must be at least KES 100 (10,000 cents).
- The terms must state all of this before payment. Check them legally before using real money.

```
services/billing/
  build.gradle.kts
  src/main/java/ticketing/billing/
    BillingApplication.java    start the application
    config/                    settings, security, provider credentials
    domain/
      Invoice.java             immutable snapshot and number
      Payment.java             pending, succeeded, failed
      Refund.java              refund states
      Payout.java              gross, refunds, 10% fee, net
      Deposit.java             due, held, returned, applied
    app/
      CreateInvoice.java       from order.created
      StartPayment.java        request money from the provider
      HandleCallback.java      verify and record once
      ReconcilePayments.java   query payments stuck pending
      RefundOrder.java         refund with retries
      CancelEventFunds.java    refunds, payout, deposit
      SettlePayout.java        admin-approved payout
    adapter/
      persistence/             repositories
      provider/                PaymentProvider, Mpesa, Card, Fake
      messaging/               outbox and consumers
    web/                       controllers and callback endpoint
  src/main/resources/          application.yaml, templates/invoice_v1.html, db/migration/
  src/test/java/               unit, integration, provider contract
```

**Tests**

- A callback sent five times records one payment.
- A forged or wrong-amount callback does not mark anything paid.
- A lost callback is recovered by reconciliation.
- A zero invoice settles without calling the provider.
- Refunds never exceed the amount paid, including under parallel requests.
- Cancelling twice refunds once.
- Deposit arithmetic: less than, equal to and more than actual costs.

**Edge cases**

| Case | Expected behaviour |
| --- | --- |
| Provider times out | Keep *pending* and query; never assume failure and charge again |
| Buyer pays twice | Accept one, refund the other |
| Callback arrives before the request is saved | Keep it and match later |
| Callback cannot be proven genuine | Confirm with a status query |
| Refund fails (closed or changed account) | Retry, then queue for an admin |
| Event cancelled with payments still pending | Refund any that later succeed |
| Cancellation after payout | Block: payout happens only after completion |
| Ticket price below the transaction cost | Reject below the KES 100 minimum paid price (ADR 015) |

## 4. Identity service (Java)

Owns `users`, `organisations`, `organisation_members`. Sessions and one-time codes live in Redis.

```
services/identity/
  build.gradle.kts
  src/main/java/ticketing/identity/
    IdentityApplication.java
    config/                  security, password hashing, signing keys
    domain/                  User.java, Organisation.java, Role.java, OneTimeCode.java
    app/
      RegisterUser.java      create account, request verification
      SignIn.java            check credentials, start session
      ResetPassword.java     single-use link, end sessions
      VerifyGuestPhone.java  send and check code, issue guest token
      ApproveOrganiser.java  admin decision
      ManageMembers.java     add and remove members
      IssueTokens.java       short-lived signed tokens, public keys
    adapter/                 persistence/, redis/, messaging/
    web/                     controllers, rate limiting
  src/main/resources/        application.yaml, db/migration/
  src/test/java/
```

**Tests**

- Duplicate email in different case is rejected without revealing the account.
- Codes expire, allow three tries and work once.
- A guest token cannot be used for another phone.
- A password reset ends existing sessions.
- A normal user cannot call admin actions.

**Edge cases**

| Case | Expected behaviour |
| --- | --- |
| Attacker triggers many SMS messages | Limit by phone, address and overall spend |
| Guest later registers with the same phone | Link past orders only after verification |
| Member removed while signed in | Access ends when the short token expires |
| Last member removes themselves | Refuse |
| Phone written as 07..., +254... | Normalise to one format before limits |
| Signing key rotated | Publish old and new keys during the overlap |

## 5. Events service (Go)

Owns `events`, `ticket_types`, `event_staff`.

```
services/events/
  go.mod
  cmd/server/main.go           wiring and shutdown
  internal/
    config/config.go           settings
    domain/event.go            states and publishing rules
    domain/ticket_type.go      price, capacity, sales window
    app/create_event.go        drafts and edits
    app/publish_event.go       checks approval, deposit, ticket types
    app/cancel_event.go        cancel once, announce
    app/complete_event.go      scheduled after end time
    app/assign_staff.go        verified users only
    adapters/postgres/         queries
    adapters/broker/           outbox publisher
    adapters/clients/          Identity, Booking, Billing calls
    transport/http/            handlers, auth, validation
  migrations/
  tests/                       lifecycle, permissions, contract
```

**Tests**

- Publishing fails without approval, ticket types or a required deposit.
- An organiser cannot read or change another’s event.
- Cancelling twice announces once.
- End before start, negative price and negative capacity are rejected.

**Edge cases**

| Case | Expected behaviour |
| --- | --- |
| Delete a ticket type with sales | Stop its sale instead |
| Capacity change while Booking is unreachable | Refuse and ask to retry |
| Date moved after sales | Notify buyers and offer 100% full refunds within 7 days per ADR 016 |
| Cancel a completed event | Refuse |
| Two members edit at once | Version number; the older save is refused |
| Event spans midnight or several days | Store start and end with time zone |

## 6. Notifications service (Go)

Owns `deliveries` (message ID, channel, status, attempts).

```
services/notifications/
  go.mod
  cmd/worker/main.go            start consumers and shutdown
  internal/
    config/config.go
    domain/message.go           channel, recipient, expiry
    app/dispatch.go             deduplicate, render, send
    app/retry.go                backoff and dead-letter rules
    adapters/broker/            consumer
    adapters/postgres/          deliveries
    adapters/email/             provider and fake
    adapters/sms/               provider and fake
    templates/                  email and SMS text
    transport/http/             health and delivery status
  migrations/
  tests/                        duplicates, retries, templates
```

**Tests**

- A repeated message is sent once in normal operation.
- Temporary failures retry with growing delays; permanent ones go to the dead-letter queue.
- An expired one-time code is never sent.
- Codes and links do not appear in logs.

**Edge cases**

| Case | Expected behaviour |
| --- | --- |
| Crash after sending, before recording | A duplicate is possible; keep the content harmless to repeat |
| Guest gave no email | Send the ticket link by SMS |
| Email bounces | Record it; let the buyer correct it after verification |
| Thousands of cancellation notices | Throttle, keeping one-time codes on a priority queue |

## Open decisions

None. All M0 design decisions are recorded in the ADR index.

## Checklist before real money

- [ ] Legal review of the deposit terms, cancellation fee, and refund wording (ADR 015).
