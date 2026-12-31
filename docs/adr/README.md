# Architecture Decision Records

This folder records the key design decisions for this project. A changed decision gets a new ADR that supersedes the old one.

| Number | Title | Status |
|---|---|---|
| 001 | [Microservices architecture](001-microservices-architecture.md) | Accepted |
| 002 | [Monorepo with shared contracts](002-monorepo-shared-contracts.md) | Accepted |
| 003 | [Service-owned data on shared infrastructure](003-database-per-service-schema.md) | Accepted |
| 004 | [Multiple languages across services](004-polyglot-languages.md) | Accepted |
| 005 | [PostgreSQL as the source of truth](005-postgresql-source-of-truth.md) | Accepted |
| 006 | [Redis seat holds and conditional final sale](006-redis-seat-holds.md) | Accepted |
| 007 | [RabbitMQ with outbox and inbox tables](007-rabbitmq-outbox-inbox.md) | Accepted |
| 008 | [Platform collects money and pays organisers after the event](008-platform-collects-and-pays-out.md) | Accepted |
| 009 | [Full refunds on cancelled events](009-cancelled-event-full-refund.md) | Accepted |
| 010 | [Organiser deposit for paid events](010-organiser-deposit-for-paid-events.md) | Accepted |
| 011 | [Guest booking with phone verification](011-guest-booking-verification.md) | Accepted |
| 012 | [On-demand HTML tickets and invoices](012-on-demand-html-rendering.md) | Accepted |
| 013 | [Online-only check-in for version one](013-online-only-check-in.md) | Accepted |
| 014 | [Local-first development](014-local-first-development.md) | Accepted |
| 015 | [Deposit rate, fees, and minimum ticket price](015-deposit-rate-and-fees.md) | Accepted |
| 016 | [Refund policy for buyer cancellations, date moves, and post-entry requests](016-refund-policy-and-date-moves.md) | Accepted |
| 017 | [Deposit clearing required before paid event publication](017-deposit-clearing-before-publication.md) | Accepted |
| 018 | [Manual gate fallback during network outages](018-gate-network-fallback.md) | Accepted |
| 019 | [Local infrastructure and service scaffolding](019-local-infrastructure-and-service-scaffolding.md) | Accepted |
| 020 | [Shared API, RPC, and event schema contracts](020-shared-api-rpc-event-schema-contracts.md) | Accepted |
| 021 | [Shared service platform conventions](021-shared-service-platform-conventions.md) | Accepted |
| 022 | [CI pipelines with change detection and Python CI scripts](022-ci-pipelines-change-detection.md) | Accepted |
| 023 | [Python fake payment provider and load testing harness](023-fake-payment-provider-and-load-tests.md) | Accepted |
| 024 | [Platform cut of 10% on successful events](024-platform-cut-ten-percent.md) | Accepted |
| 025 | [Billing service uses Maven wrapper](025-billing-maven-build.md) | Accepted |
