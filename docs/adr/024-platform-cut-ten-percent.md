# ADR 024: Platform cut of 10% on successful events

- Status: accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

ADR 008 and the billing design say the organiser payout is gross less refunds and a fee, but the fee rate is not defined.

## Decision

We will take a platform cut of 10% of gross ticket sales less refunds. The organiser bears the fee, which is deducted from the payout. The buyer pays the listed ticket price.

## Alternatives considered

- Not stated

## Consequences

- Positive: the organiser keeps 90% of gross ticket sales less refunds.
- Negative: the fee rate is fixed and not tiered.
- Follow-up: Billing calculates the fee on payouts.
