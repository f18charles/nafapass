# 012: On-demand HTML tickets and invoices

- Status: Accepted
- Date: 2026-12-30

## Context

The platform needs to provide tickets and invoices while keeping storage low.

## Decision

Render tickets and invoices on demand from versioned HTML templates, with no stored generated files. Invoices keep a snapshot. Template tooling and snapshot fields are not yet decided.

## Alternatives

- Stored PDFs.

## Consequences

Good:

- Less to store.

Bad:

- Old template versions must be kept.
