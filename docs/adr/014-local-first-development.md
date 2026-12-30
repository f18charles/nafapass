# 014: Local-first development

- Status: Accepted
- Date: 2026-12-30

## Context

Development happens on a 4-core i5 machine with 8 GB RAM. Free cloud hosting sleeps and stops background workers.

## Decision

Run locally first. Cloud hosting is a later demo. The cloud host and deployment setup are not yet decided.

## Alternatives

- Free cloud tiers from the start.

## Consequences

Good:

- Avoids free hosting that sleeps and stops background workers.

Bad:

- Laptop memory limits what can run at once.
