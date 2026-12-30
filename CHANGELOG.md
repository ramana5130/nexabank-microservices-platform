# Changelog

All notable changes are documented here. The format follows [Keep a Changelog](https://keepachangelog.com/) and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Changed
- Converted the Gradle build and settings scripts from Kotlin DSL to Groovy DSL.

## [0.1.0] - 2026-12-20

### Added
- Gradle Kotlin DSL multi-project monorepo on Java 21 and Spring Boot 4.1.
- Customer Service: registration and KYC decision workflow.
- Account Service: account opening gated on verified KYC, deposits, freezing, atomic and idempotent transfer posting.
- Transaction Service: idempotent transfer API with safe retry semantics.
- Per-service SQL Server databases with Flyway migrations.
- Docker Compose for SQL Server with automatic database creation.
- Problem-detail error responses and Bean Validation on every endpoint.
- Unit tests for the service layer of all three services.
- Postman collection covering the happy path and the main failure cases.
- Architecture Decision Records 0001 to 0003.
