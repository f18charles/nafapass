# 007: RabbitMQ with outbox and inbox tables

- Status: Accepted
- Date: 2026-12-30

## Context

Services need reliable message delivery that tolerates repeated messages.

## Decision

Use RabbitMQ with outbox and inbox tables. Consider Kafka later for event streams. When to introduce Kafka is not yet decided.

## Alternatives

- Direct calls only.
- Kafka from the start.

## Consequences

Good:

- Provides reliable delivery that tolerates repeats.

Bad:

- Introduces eventual consistency across services.
