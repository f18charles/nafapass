# ADR 017: Deposit clearing required before paid event publication

- Status: Accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

Organisers of paid events must pay a refundable deposit before publishing (per ADR 010 and ADR 015). A decision is required on whether ticket sales can begin before the deposit payment successfully clears through the payment provider.

## Decision

We will require that **the organiser's deposit payment must be fully settled and cleared** before a paid event can be published and go on sale (`event.published`). 

- Free events bypass deposit checks completely and publish immediately upon meeting event validation rules.
- If an organiser pays the deposit and then cancels the event while still in draft (before publication), the deposit is refunded in full minus any non-refundable gateway fees.
- If the deposit payment fails or times out, publishing is blocked (`event.published` is not emitted), and the organiser is prompted to retry payment.

## Alternatives considered

- Allow sales to start while deposit payment is pending — rejected: exposes the platform to financial risk if ticket sales occur but the deposit payment ultimately fails or bounces.
- Require manual admin approval for every deposit before sale — rejected: introduces operational bottlenecks and slows down event creation unnecessarily.

## Consequences

- Positive: Zero financial exposure from uncleared deposits; guarantees that cancellation coverage funds are secured before any tickets are sold.
- Negative: Organisers experience a brief delay between initiating deposit payment and being able to publish their event (dependent on payment provider webhook confirmation).
- Follow-up: Enforce deposit clearing check in Events service `publish_event.go` and Billing service deposit status tracking (issues #21-#22, #29-#32).
