# ADR 025: Billing service uses Maven wrapper

- Status: accepted
- Date: 2026-12-31
- Decision owners: Favor Charles Owuor (f18charles)

## Context

The Billing design document and issue #29 mention Gradle. The repository root rules and
CI `java-tests` job use Maven with `./mvnw verify` for Java services. Identity already
uses Maven, and the hygiene check expects service-level `README.md`, `.env.example`,
`Dockerfile`, and `migrations/`.

## Decision

We will build the Billing service with the Maven wrapper `./mvnw`, Java 21, Spring Boot
4.1.2, and Flyway migrations under `services/billing/migrations/`.

## Alternatives considered

- Gradle with `build.gradle.kts` — rejected because it conflicts with AGENTS.md and the
  existing CI job.

## Consequences

- Positive: Billing matches Identity and CI, with one Java build command.
- Negative: Billing differs from the Gradle mention in the historical design document.
- Follow-up: Update AGENTS.md phase and commands when Billing is added.
