# Foundgine ORM execution core (.NET)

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

The .NET ORM adapter is EF Core. The semantic execution core remains provider-neutral and owns plan validation, authorization provenance, projection, relationship execution shape, pagination contracts, and mutation safety. EF Core translates the accepted expression tree into database operations.

```text
Semantic Operation
  -> Authorization Binding
  -> Semantic Plan / ExecutionIR
  -> provider capability gate
  -> generated, strongly typed expression fragments
  -> EF Core IQueryable / Criteria translation
  -> database
```

## Boundaries

- The provider-neutral core does not reference an ORM package.
- Generated maps provide strongly typed entity/field bindings; runtime entity discovery is not the execution strategy.
- Authorization predicates are composed as mandatory narrowing predicates. Missing authorization context fails closed.
- Projection selects requested fields; relationship execution batches child keys and applies child authorization independently.
- Unsupported query shapes fail before database execution. A declared capability is not proof of translation or runtime conformance.
- Mutations validate the complete batch before writes, use one transaction boundary, preserve authorization filters, and roll back on failure.

## Capability status

The authoritative, machine-readable status is `src/csharp/conformance/orm/provider-conformance-matrix.json`. It separates implementation, SQL translation, runtime execution, Native AOT publish, and native execution evidence. `test-defined-not-run` is not a pass. Aggregate cursor pagination remains disabled until a real database test proves mixed aggregate/ordinary keyset boundaries, stable tie-breaking, and authorization on every page.

## Verification

Run `dotnet test src/csharp/tests/Foundgine.Orm.Tests/Foundgine.Orm.Tests.csproj -c Release`. Native AOT validation is described in `src/csharp/aot/README.md`. CI certification is scoped to native `linux-x64` and `linux-arm64` runs and requires publish, exact semantic success marker, warning-baseline, provenance, integrity, and attestation checks.
