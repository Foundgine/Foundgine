# Foundgine feature and capability wiki

This wiki explains Foundgine by **capability and architectural responsibility**, not by release. It is intended for application developers, platform engineers, provider authors, and contributors working across the .NET and Java implementations.

Foundgine is an open-source **enterprise platform** for building governed business systems in .NET and Java. You describe your business models, where their data lives and who may do what in YAML. Foundgine compiles that description into a **backend API** for each service and, when an answer needs data from several services, a **workflow that stitches the parts together**. Meaning, validation and permissions are applied the same way whether a request comes from an app, an API, GraphQL, a workflow or an AI assistant. The semantic layer is one part of the platform, not all of it. Underneath, it is a configurable semantic and execution boundary that separates application meaning, persistence mapping, authorization and execution from the interfaces and agents that consume them. Fluent configuration remains a first-class code-first experience; the YAML v1 contract adds the declarative path for models, service ownership, integration topology, composites and stitched workflows.

## Start here

**Evaluating Foundgine?** Begin with [Why Foundgine?](why-foundgine.md) for the enterprise problem, where it fits alongside existing technology, the expected business value, and what should be measured in a pilot.


> **New to this? In plain words.** Foundgine sits between your callers (apps, APIs, AI agents) and your data. **Providers** do the database and infrastructure work; **extensions** connect tools like GraphQL, Keycloak and Temporal. Foundgine decides what is allowed.

**Concepts**

1. [Core concepts](core-concepts.md) — the vocabulary and boundaries used throughout Foundgine.
2. [Semantic model and metadata](semantic-model.md) — how physical application metadata becomes a stable semantic contract.
3. [Fluent model configuration and C# / Java parity](fluent-configuration.md) — current configuration classes, composition roots and evidence-based parity rules.
4. [YAML-driven architecture and cross-source stitching](yaml-driven-architecture.md) — declarative integration contracts, compiler pipeline, host-owned authority, and bounded parent/child stitching.
5. [Intent, grounding and retrieval](intent-grounding.md) — how caller language is resolved without granting authority.
6. [Planning and execution](planning-execution.md) — how resolved requests become validated plans and provider work.
7. [Authorization and warrants](authorization-security.md) — how identity, scope, authority, and execution trust are separated.
8. [Mutation lifecycle](mutations.md) — propose, dry-run, approve, and execute.
9. [Gateway, events and live updates](gateway-events.md) — exposing capabilities through a stable facade.

**Providers (databases, ORMs, search, events)**

1. [Provider catalogue](providers.md) — **every provider by name**, in plain words: SQL, **EF Core**, **JPA**, in-memory, Elasticsearch, pgvector, PostgreSQL retrieval, event store, outbox, gateway, MCP, AI models.
2. [ORM providers: EF Core (.NET) and JPA (Java)](orm-providers.md) — use the ORM you already have; permissions are still always enforced; honest maturity table.
3. [Providers and storage](providers-storage.md) — conceptual provider contracts and safety boundaries.
4. [Fluent semantic reads (`SemanticQuery`)](semantic-query-builder.md) — build a read with the same builder in C# and Java; generic CRUD next to it.

**Extensions, AI and client SDKs**

1. [Extensions](extensions.md) — GraphQL, Keycloak and Temporal in one place (the old Integrations page now points here).
2. [AI agents and MCP](agents-mcp.md) — safe tool discovery and invocation patterns.
3. [Agent token economics](agent-token-economics.md) — what work in the service saves the agent, with measured results and their limits.
4. [Agent and framework integrations: MAF, LangChain4j, Spring Boot](agent-framework-integrations.md) — put Foundgine behind agent frameworks and host it in Spring.
5. [Client SDKs: TypeScript, Python, WebAssembly](client-sdks.md) — thin clients for calling a running server's MCP and workflow endpoints.

**Trust, proof and operations**

1. [Insights, evidence and auditing](insights-evidence-auditing.md) — receipts, audit, diagnostics and live events.
2. [Approvals, audit and governance](approvals-audit-governance.md) — who said yes, and can we prove it.
3. [Conformance and hardening](conformance-hardening.md) — what is proven versus only implemented.
4. [AOT and generated metadata](aot.md) — build-time metadata generation and trimming-friendly deployment.
5. [Operations and extension points](operations.md) — configuration, diagnostics, testing, and adding capabilities.
6. [Scaling out with KEDA](scaling-with-keda.md) — running identical replicas, shared checks, safe background workers and an example autoscaling manifest.

**Reference**

1. [Cross-language implementation map](implementation-map.md) — where capabilities live in C# and Java.
2. [Glossary (plain words)](glossary.md) — short, friendly definitions.

> Looking for **EF Core** or **JPA**? Go to [ORM providers](orm-providers.md). Looking for GraphQL, Keycloak or Temporal? Go to [Extensions](extensions.md). Using Microsoft Agent Framework, LangChain4j or Spring Boot? Go to [Agent and framework integrations](agent-framework-integrations.md). Calling a server from TypeScript, Python or WebAssembly? Go to [Client SDKs](client-sdks.md).

## Documentation principles

- **Feature first:** pages explain a capability, its purpose, its lifecycle, its constraints, and its components.
- **Version neutral:** version numbers belong in release notes and package metadata, not in the conceptual organization of the wiki.
- **Source-linked:** component names are tied to source folders and public API documentation. Exact signatures should always be checked against the code for the target package.
- **Honest parity:** a concept may exist in both implementations while provider coverage, hosting adapters, or operational maturity differ. See the implementation map and verify the concrete module before assuming parity.

## Canonical architectural invariant

> Metadata describes what exists. Semantic configuration describes what it means. YAML can declare integration topology and mappings. Authorization describes what may be exercised. Intent describes what the caller wants.

Discovery and retrieval do not grant execution authority. A successful semantic match is not an authorization decision, and a plan is not permission to execute it.
