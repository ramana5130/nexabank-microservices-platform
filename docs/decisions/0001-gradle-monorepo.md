# ADR 0001: Gradle (Kotlin DSL) multi-project monorepo

- Status: accepted
- Date: 2026-12-20

## Context

The platform will contain many services plus infrastructure, documentation and a frontend. We need one place to build, test and version them together while keeping services independently deployable.

## Decision

Use one Git repository with a Gradle Kotlin DSL multi-project build. Plugin versions are declared once in the root build; configuration shared by all backend services lives in `backend/build.gradle.kts`. Each service has its own source tree and, when needed, its own `build.gradle.kts` for service-specific dependencies. Services do not share business code. A `common` module, when introduced, will hold event contracts only.

## Alternatives considered

- **Maven multi-module.** Equivalent capability and more familiar to some teams. Gradle was chosen by the author, and its incremental build and build cache suit a growing service count.
- **One repository per service.** Stronger isolation, but heavy overhead for a single-author portfolio project and harder to demonstrate end-to-end changes.

## Consequences

- One command builds and tests everything: `./gradlew build`.
- A single pull request can change a contract and both sides of it.
- If services later need separate release cycles, they can be split out because they share no code.
