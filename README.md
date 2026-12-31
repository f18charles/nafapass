# event-booking-ms

A ticketing platform where organisers publish events, customers book free or paid tickets and receive a QR code, and gate staff check each ticket in exactly once. The platform collects payments, pays organisers after the event and refunds buyers if it is cancelled.

**Status:** Backend services through M6 Notifications, plus contract tests, E2E flows,
and load/concurrency tests. This is a learning project built to production-grade standards.

## Who uses it

- **Organisers** create events and ticket types, and manage bookings.
- **Customers** book with an account or as guests, then view or print tickets and invoices.
- **Gate staff** scan or type a ticket code.
- **Platform admins** approve organisers, handle refunds and release payouts.

## Planned stack

| Service | Language |
|---|---|
| Booking | Rust |
| Ticketing and entry | Rust |
| Billing | Java |
| Identity | Java |
| Events | Go |
| Notifications | Go |

PostgreSQL, Redis and RabbitMQ, with Kafka and ClickHouse later. React and TypeScript frontend after the APIs. Python for CI scripts and load tests.

## Roadmap

| Milestone | Goal |
|---|---|
| M0 | Design freeze |
| M1 | Foundation: repo, Docker Compose, CI |
| M2 | Booking core, with no overselling |
| M3 | First thin path: publish, book free, issue, check in |
| M4 | Identity |
| M5 | Payments, refunds, deposits, payouts |
| M6 | Notifications |
| M7 | Frontend |
| M8 | Hardening and load testing |
| M9 | Experiments |

## Decisions

Architecture Decision Records are in [`docs/adr/`](docs/adr/README.md).
