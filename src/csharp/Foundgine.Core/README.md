# Foundgine.Core

<!-- foundgine-intro:start -->
## About Foundgine

[Foundgine](https://foundgine.io/) lets AI or any caller ask your business while your data rules stay in control. It is open source. The server side runs on .NET and Java. This is one part of the [Foundgine repository](https://github.com/Foundgine/Foundgine/blob/main/README.md).

**Start here:** run the [.NET starter](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain/README.md).

### What Foundgine can do

The whole project offers the following. This package may provide only part of it; see the [full capability list](https://github.com/Foundgine/Foundgine/blob/main/README.md#capabilities).

- **Describe your business:** Models, fields, relationships and everyday names, in fluent code or YAML (.NET, Java); Semantic model versioning, and versioned runtimes that drain before retiring (.NET, Java); Code and contract generation from YAML (`foundgine-codegen`); you still write entity classes and host the API (Python tool for .NET, Java); Project setup command line (`init`, `generate`) (.NET); Build-time source generators and annotation processing (AOT-friendly) (.NET, Java).
- **Understand a request:** Discover what the current caller may ask for (.NET, Java); Match words to what you described, and ask for clarification instead of guessing (.NET, Java); Optional search-backed matching with Elasticsearch/OpenSearch or PostgreSQL pgvector (.NET, Java); PostgreSQL `pg_search` and Apache AGE retrieval (experimental) (.NET, Java).
- **Control access:** Identity supplied by your application; field, row and tenant rules checked on each request (.NET, Java); Signed, short-lived, single-use warrants with revocation (.NET, Java); Human approval for changes, including a second person (off unless you require it) (.NET, Java); Limits on request size and complexity (.NET, Java); Keycloak sign-in integration (.NET, Java).
- **Read and change data:** Reads with filtering, sorting, paging, related records and totals (support varies by provider) (.NET, Java); Changes with dry run, approved execution, safe retries (idempotency) and recovery (.NET, Java); Data providers: SQL, in-memory, and EF Core (.NET) or JPA (Java) (.NET, Java); Opt-in cache for authorized results, in process or in Redis/Valkey/Garnet (.NET, Java).
- **Connect callers:** HTTP, GraphQL and MCP endpoints (.NET, Java); AI agent integrations: Microsoft Agent Framework (.NET); AI agent and framework integrations: LangChain4j and Spring Boot (Java); Client SDKs that call a Foundgine server (Python, TypeScript, WebAssembly).
- **Run across systems:** Long-running workflows on Temporal, with approval steps (.NET, Java); One answer assembled from several services (federation) (.NET, Java); Event store and outbox for reliable delivery (.NET, Java); Change data capture over Kafka with Debezium (.NET); Records of decisions and audit events you can check (.NET, Java).
<!-- foundgine-intro:end -->

## Purpose

`Foundgine.Core` is the foundation of Foundgine 3.x. It contains the provider-independent contracts and semantic structures that describe **what an application or agent wants to do**, without coupling that intent to a database, GraphQL server, MCP transport, LLM, or specific execution provider.

## What this package provides

- Semantic model and semantic entities/relationships.
- Metadata and structural discovery primitives.
- Read and mutation intent contracts and serialization support.
- Provider-independent intermediate representations, execution contracts, and planning primitives.
- Core abstractions, identifiers, contracts, predicates, projections, traversal and operation structures used by Foundgine.

## What it does not provide

This package does **not** execute database operations and does not provide:

- PostgreSQL, SQL, in-memory, Elasticsearch, or vector storage providers.
- GraphQL hosting or Hot Chocolate integration.
- MCP transport or an LLM client.
- Application orchestration or concrete runtime execution. `Foundgine.Core.Execution` contains contracts/IR only; `Foundgine.Runtime` performs orchestration.

## When to install it

Install `Foundgine.Core` when you are building or consuming the semantic layer directly, implementing a custom provider/integration, or need the shared Foundgine contracts without the higher-level runtime and provider stack. Most ordinary applications should also install `Foundgine.Runtime` and an appropriate `Foundgine.Providers` integration.

## What is expected from the consumer

You are responsible for creating/composing the semantic model and supplying the execution/runtime components needed by your application. `Foundgine.Core` deliberately does not choose a storage system or application transport for you.

## Install

```bash
dotnet add package Foundgine.Core --version 3.5.0
```

## Relationship to other Foundgine packages

`Foundgine.Core` is the base layer. `Foundgine.Runtime` builds the application execution boundary on top of it; `Foundgine.Extensions` provides optional integrations; `Foundgine.Providers` supplies concrete providers and integrations.
