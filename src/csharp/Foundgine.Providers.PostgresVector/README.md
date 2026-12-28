# Foundgine.Providers.PostgresVector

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

`Foundgine.Providers.PostgresVector` (namespace `Foundgine.Providers.Storage.PostgresVector`) is the optional PostgreSQL `pgvector` provider for Foundgine lexical grounding.

## What is in this package

- `PgVectorOptions` — configuration for the pgvector integration.
- `PgVectorSemanticLexiconIndexClient` — stores/indexes embeddings for a projected frozen semantic lexicon.
- `PgVectorSemanticLexicalCandidateSource` — retrieves nearest-neighbor lexical candidates from PostgreSQL/pgvector.
- `AssemblyInfo` package metadata.

## Boundary

```text
frozen semantic contract
        ↓
semantic lexicon projection + embeddings
        ↓
PostgreSQL / pgvector
        ↓
ranked candidate + evidence
        ↓
SemanticLexicalResolver
        ↓
authorization / planning / execution
```

Vector similarity is a retrieval signal, not semantic authority. The frozen contract remains authoritative for topology and legal semantic paths.

This package is separate from `Foundgine.Providers.Storage.Sql`: SQL execution and PostgreSQL relational retrieval live in `Foundgine.Providers.Storage.Sql`, while this package supplies pgvector-backed approximate retrieval.

## Install

```bash
dotnet add package Foundgine.Providers   # includes this integration
```

Use it when vector similarity is useful for grounding free-form language against a Foundgine semantic lexicon.
