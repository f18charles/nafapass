# ADR 015: Deposit rate, fees, and minimum ticket price

- Status: accepted
- Date: 2026-12-30
- Decision owners: Favor Charles Owuor (f18charles)

## Context

ADR 010 requires a refundable deposit for paid events but leaves the cost rate, minimum deposit, and cancellation fee undecided. On cancellation the deposit must cover actual transaction costs plus a stated fee, so the platform does not absorb them. Values must be concrete, stateable in the terms, and stored as integer cents in KES (M-Pesa and card providers per the billing design).

## Decision

We will set:

- Estimated cost rate: 5% (500 bps) of expected gross at capacity.
- Minimum deposit: KES 2,000 (200,000 cents).
- Cancellation fee: flat KES 5,000 (500,000 cents), charged on top of actual transaction costs when a paid event is cancelled.
- Minimum paid ticket price: KES 100 (10,000 cents).
- Actual transaction costs: payment capture fees, refund fees, and notification delivery costs for the event.
- Shortfall: invoiced by Billing, payable within 14 days; the organiser cannot publish new paid events until it is settled (per ADR 010).

## Terms wording

Shown to the organiser before the deposit is charged:

- Paid events require a refundable deposit before publishing: 5% of expected gross at capacity, minimum KES 2,000.
- If the event completes successfully, the deposit is returned with the payout.
- If the event is cancelled, buyers are refunded in full and the payout is cancelled. The deposit covers actual transaction costs (payment, refund, and notification fees) and a flat cancellation fee of KES 5,000; the remainder is returned.
- If costs exceed the deposit, the organiser owes the difference and cannot publish new paid events until it is paid.
- Free events require no deposit. Paid ticket prices must be at least KES 100.

## Legal review checklist

- [ ] Legal review of the deposit terms, cancellation fee, and refund wording before real money is used (due before Billing M1 work, issues #29–#32).

## Alternatives considered

- Cost rate 4% (400 bps) — rejected: a heavy M-Pesa/card refund mix could exceed the estimate and trigger shortfalls.
- Cost rate 6% (600 bps) — rejected: raises the barrier for small organisers.
- Minimum deposit KES 1,000 (100,000 cents) — rejected: may not cover a cancellation of a small paid event.
- Minimum deposit KES 5,000 (500,000 cents) — rejected: heavier barrier for small organisers.
- Cancellation fee as 5% of expected gross — rejected: hard to pre-state in the terms.
- Tiered cancellation fee — rejected: more complex to state, review, and implement.
- Minimum ticket price KES 50 (5,000 cents) — rejected: per-transaction fees become a larger share of the price.
- Minimum ticket price KES 200 (20,000 cents) — rejected: pushes cheap real events off the platform.

## Consequences

- Positive: deterministic deposit calculation; cancellation costs stay with the organiser; ticket prices stay above per-transaction costs.
- Negative: the flat fee is a real cost even for cancelling small events; the minimum deposit remains a barrier for small organisers.
- Follow-up: Billing enforces the deposit, fee, and shortfall invoice (issues #30–#32); Events enforces the minimum ticket price at publish (issue #22); legal review before real money.
