# 004: Multiple languages across services

- Status: Accepted
- Date: 2026-12-30

## Context

This project is built for learning to production-grade standards, with a focus on robustness and performance.

## Decision

Use Rust for Booking and Ticketing, Java for Billing and Identity, Go for Events and Notifications, and Python for CI and load tests. Frameworks and libraries are not yet decided.

## Alternatives

- One language for everything.
- Go for most services.

## Consequences

Good:

- Supports robustness, performance, and learning across multiple languages.

Bad:

- Three service toolchains to maintain.
- Slow Rust builds.
