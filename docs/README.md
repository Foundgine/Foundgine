# Foundgine documentation

**The Governed Execution Layer for Enterprise Applications and AI.** Applications and AI agents need access to business capabilities. Foundgine provides one governed execution boundary between callers and business systems, keeping identity, permissions, business rules and execution under application control.

The application remains in control of identity, permissions, business rules and execution. AI expresses intent; it never becomes the authority. Foundgine does not replace identity providers or become the owner of business authorization. The host application supplies trusted identity and policy; Foundgine provides the governed execution boundary. Requests that go around it are not checked by it.

Foundgine is an open-source **enterprise platform** for building governed business systems in .NET and Java. You describe your business models, where their data lives and who may do what in YAML. Foundgine compiles that description into a **backend API** for each service and, when an answer needs data from several services, a **workflow that stitches the parts together**. Meaning, validation and permissions are applied the same way whether a request comes from an app, an API, GraphQL, a workflow or an AI assistant. The semantic layer is one part of the platform, not all of it.

This directory contains the technical documentation for the .NET and Java implementations and the supporting client SDKs. The two server implementations share the same architecture and vocabulary; pages call out language-specific differences where they matter. The source code, tests, package metadata and CI workflows are authoritative when documentation and implementation disagree.

The repository itself is the source of truth. Documentation describes implemented architecture and tested behavior; it does not use old release notes or historical benchmark snapshots as current product guidance.

## Read in order

This is a suggested reading path. Start at [Getting started](GETTING-STARTED.md) and follow the links that match your task.

1. [Getting started](GETTING-STARTED.md) — build the repository and run the main sample.
1. [Federation: the Customer 360 sample](FEDERATION.md) — the main sample, explained completely: owned domains, shared identity, stitched workflows, composites and outbox sync.
2. [Why Foundgine](WHY-FOUNDGINE.md) — the problem, and the boundary it draws.
3. [Product positioning and commercial strategy](PRODUCT-POSITIONING-AND-COMMERCIAL-STRATEGY.md) — target buyers, differentiation, business value and evidence requirements.
4. [What Foundgine is designed for](APPLICATION-CATEGORIES.md) — what, how, where it fits, and the categories of applications it targets.
5. [Architecture](ARCHITECTURE.md) — the intent-to-provider pipeline.
   - [YAML-first configuration contract v1](architecture/yaml-configuration-v1.md) — the language-neutral integration schema, versioning, security, composition and conformance rules.
6. [Metadata → Semantics](METADATA-TO-SEMANTICS.md) — what exists versus what it means.
7. [Mapping and connections](MAPPING.md) — how the semantic model attaches to the physical EF Core or JPA model.
8. [Open Intent API](OPEN-INTENT-API.md) — typed, dynamic, and JSON ways to express intent.
9. [Lexical grounding](LEXICAL-GROUNDING.md) — resolving free-form language against the semantic contract.
10. [Grounding decisions](GROUNDING-DECISIONS.md) — telling a competing meaning apart from routing noise, and when Foundgine must ask instead of guess.
    - Worked example: [alias grounding](ALIAS-EXAMPLE.md) — two wordings of one request, followed layer by layer.
11. [Authorization](AUTHORIZATION.md) — what a caller may exercise, and under what conditions.
12. [Security](SECURITY.md) — the untrusted-input boundary and fail-closed rules.
13. [Runtime](RUNTIME.md) — how a request actually moves through resolution, planning, and execution.
14. [Semantic model versioning](SEMANTIC-MODEL-VERSIONING.md) — human labels, contract fingerprints, and version-specific runtime resolution in C# and Java.
15. [.NET AOT](AOT.md) — the .NET source-generator path; the [AOT overview](wiki/aot.md) compares .NET and Java.
    - Authorization generation contract: [shared authorization IR](architecture/aot/authorization-generation-contract.md) and [version 1 schema](architecture/aot/authorization-generation-contract.md).
16. [Public API](PUBLIC-API.md) — the shape of the day-to-day application surface.
17. [AI agents](AI-AGENT.md) — exposing capabilities to agents and MCP without granting database authority.
18. [PostgreSQL E2E](POSTGRES-E2E.md) — the real database integration path.
19. [Testing](TESTING.md) — how the boundaries above are proven, not just asserted.
20. [Source coverage](SOURCE-COVERAGE.md) — where implementation and test evidence live.
21. [Agent and framework integrations](wiki/agent-framework-integrations.md) — Microsoft Agent Framework, LangChain4j and Spring Boot.
22. [Client SDKs](wiki/client-sdks.md) — the TypeScript, Python and WebAssembly clients for a running server.
23. [AI and search access](AI-ACCESS.md) — reading, cloning and indexing this repository with AI tools and search engines.

## Side-by-side comparisons

- [Why Foundgine in the comparison samples](comparisons/WHY-FOUNDGINE.md) — fluent configuration, adoption path, what the samples demonstrate, and claims that still need evidence.
- [.NET: Foundgine vs Hot Chocolate + EF Core](../src/csharp/samples/Foundgine.Comparison/README.md).
- [Java: Foundgine vs Spring GraphQL + JPA](../src/java/samples/foundgine-comparison/README.md) — includes the current AOT annotation caveat.

## Link checking

Run `python tools/doc-audit-links.py` to validate local Markdown/HTML links.

## Documentation rules

The documentation follows four rules:

1. **Current code wins.** If prose disagrees with source or tests, the source/tests are authoritative.
2. **Implemented and planned are separated.** A planned feature is not documented as a shipped capability.
3. **Transport and provider boundaries stay explicit.** GraphQL, MCP, JSON, AI, and SQL are adapters/providers around the semantic core.
4. **Historical material stays out of the active guide.** Release notes, old benchmark runs, and implementation diaries are not part of the current documentation set.

## Feature and capability wiki

The [Foundgine feature and capability wiki](wiki/index.md) explains Foundgine by capability rather than by release, with plain-language summaries at the top of each page. Good entry points:

- [Provider catalogue](wiki/providers.md): every provider by name (SQL, **EF Core**, **JPA**, in-memory, Elasticsearch, pgvector, PostgreSQL retrieval, event store, outbox, gateway, MCP, AI models).
- [ORM providers (EF Core and JPA)](wiki/orm-providers.md): run Foundgine plans through the ORM you already use, with an honest maturity table.
- [Fluent semantic reads (`SemanticQuery`)](wiki/semantic-query-builder.md): one read builder with the same members in C# and Java, with snippets for both.
- [Extensions](wiki/extensions.md): GraphQL, Keycloak and Temporal in one place.
- [Agent and framework integrations](wiki/agent-framework-integrations.md): Microsoft Agent Framework (.NET), LangChain4j and Spring Boot (Java).
- [Client SDKs](wiki/client-sdks.md): TypeScript (`@foundgine/typescript`), Python (`foundgine`) and WebAssembly (`@foundgine/wasm`) transport clients.
- [Insights, evidence and auditing](wiki/insights-evidence-auditing.md): receipts, audit, diagnostics and live events.
- [Glossary](wiki/glossary.md): short, friendly definitions.
## Configuration

- [YAML Configuration v1](architecture/yaml-configuration-v1.md)
- [YAML Configuration v1 — Compiler Front End](architecture/yaml-configuration-v1-implementation.md)

- [Release version policy](RELEASE-VERSION.md)
- [Repository consistency and stitching status](REPOSITORY-CONSISTENCY.md)
