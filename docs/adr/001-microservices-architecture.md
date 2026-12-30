# 001: Microservices architecture

- Status: Accepted
- Date: 2026-12-30

## Context

This event ticketing platform lets organisers publish events, customers book free or paid tickets and get a QR code, and gate staff admit each ticket once. It is built for learning to production-grade standards on a 4-core i5 laptop with 8 GB RAM.

## Decision

Build the platform as microservices: Identity, Events, Booking, Billing, Ticketing and entry, and Notifications. Build one thin path across Events, Booking, and Ticketing first.

## Alternatives

- Modular monolith first (the earlier plan).
- Managed backend.

## Consequences

Good:

- Practises building a production-grade distributed system.

Bad:

- More operational work.
- Must manage consistency across services.
