# Enterprise integration decisions

This document records the durable architecture and integration decisions for the enterprise example. Checkpoint-specific build notes and verification diaries belong in CI output, not in product documentation.

1. **Bounded contexts remain independent.** CRM and ERP own separate domain models, databases, APIs, authorization policies and deployment lifecycles. CRM uses .NET 10 and EF Core; ERP uses Java 27, Spring Boot and JPA.
2. **Foundgine is the semantic execution boundary.** It provides semantic modeling, intent resolution, authorization-aware execution and provider integration. It does not merge the CRM and ERP databases or replace their transactional domain services.
3. **Temporal owns cross-domain orchestration.** Workflows coordinate CRM and ERP activities, retries, timers, signals and recovery. Foundgine integrates with Temporal through its SDK/adapters; it does not replace the workflow engine.
4. **Keycloak owns caller identity.** Tenant, subject and role information are derived from validated tokens. Request bodies and model-generated values never establish identity or authority.
5. **Persistence remains domain-owned.** CRM uses EF Core with SQL Server. ERP uses Spring Data JPA/Hibernate with PostgreSQL, retaining native SQL where atomic idempotency, sequence allocation or row-lock semantics require it. Foundgine provides semantic access; transactional write services remain in their bounded contexts.
6. **Cross-service communication uses durable contracts.** CRM outbox and ERP inbox/idempotency records protect message delivery and replay. Correlation identifiers and tenant context flow through activities and integration messages.
7. **MCP is an application boundary, not an authorization bypass.** MCP tools call the same host authorization and application services as other interfaces. Tenant and caller identity come from the authenticated host context.
8. **Mutations require explicit lifecycle controls.** Approval, idempotency, audit, mutation ledger/recovery and outbox behavior remain host-enforced. A workflow retry must not duplicate a business mutation.
9. **Semantic stitching is contract-driven.** Cross-domain concepts are composed from domain-owned vocabularies and declared relationships. Each segment retains its own authorization context and execution warrant; composition must not widen access.
10. **Version alignment is centralized.** The current Foundgine package version is 3.4.7. .NET and Java central version properties, enterprise dependency declarations and CI inputs must move together during a release.
11. **Capability claims are evidence-led.** Documentation describes implemented architecture and explicit boundaries. Benchmark improvements, security guarantees and production-readiness claims require reproducible evidence and must not be inferred from source presence alone.

12. **YAML owns declarative semantic topology in both bounded contexts.** CRM and ERP each maintain their own YAML v1 contract for entity identities, aliases, direct relationships and provider-neutral DB source descriptors. Each host compiles and composes its own semantic overlay. Fluent/host configuration remains authoritative for authorization, physical EF/JPA mapping, database constraints, transactions and workflow registration; YAML does not create a second execution runtime.
