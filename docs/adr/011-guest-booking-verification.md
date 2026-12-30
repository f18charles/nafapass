# 011: Guest booking with phone verification

- Status: Accepted
- Date: 2026-12-30

## Context

Customers should be able to book tickets without needing to create an account.

## Decision

Guests can book with a phone number and a national ID or passport number. The phone number is verified by one-time code. Verification provider and data protection details are not yet decided.

## Alternatives

- Accounts only.

## Consequences

Good:

- No account is required to book.

Bad:

- Sensitive data must be protected.
- Fake data must be used while learning.
