# Foundgine.Providers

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

`Foundgine.Providers` contains concrete integrations that connect Foundgine's provider-independent semantic plans to application infrastructure. It is the package to use when your application needs actual storage, model/tool, MCP, or related provider implementations.

## What this package provides

The current package consolidates the provider surface into one consumer-facing package, including the relevant implementations under areas such as:

- Storage: SQL and in-memory providers.
- PostgreSQL-backed durable warrant revocation epoch anchor, explicit schema migrator, and readiness health check.
- Model/AI provider descriptors, MCP tooling, EventStore, outbox and gateway.
- Redis (warrant replay, revocation and MCP sessions for Redis, Valkey and Garnet), Microsoft Agent Framework, PostgreSQL pgvector and Elasticsearch integrations. They are separate projects in the repository (`Foundgine.Providers.Redis`, `.AgentFramework`, `.PostgresVector`, `.Elasticsearch`) but ship inside this one NuGet package, as one `foundgine-providers` artifact does on the Java side.
- MCP/tool provider integrations.
- ORM execution through the shared `Foundgine.Providers.Orm` layer and the Entity Framework Core adapter.
- AOT-friendly metadata support.
- The `Foundgine.Providers.Aot.Generator` and `Foundgine.Providers.Orm.Generator` Roslyn source generators as **build-time analyzers**.

`Foundgine.Providers` brings in `Foundgine.Core` and `Foundgine.Runtime`, plus the NuGet dependencies required by the included provider integrations. In particular, EF Core 10 and its relational / dependency-injection abstractions are restored as NuGet dependencies; their third-party DLLs are not bundled in the package. Hot Chocolate GraphQL translation _and_ secure query/mutation execution both live in `Foundgine.Extensions`, not here — add that package separately if your application uses GraphQL.

The PostgreSQL warrant revocation epoch anchor is registered with `AddFoundginePostgresWarrantRevocationEpochAnchor(dataSource)` after `PostgresSecurityWarrantRevocationEpochAnchorMigrator.Apply(dataSource)` has completed. The configured data source must target the writable primary.

The exact provider implementation you use determines which external infrastructure and configuration your application needs. Installing this package restores dependencies for the included integrations (EF Core, Npgsql, Microsoft.Extensions.AI, ModelContextProtocol, StackExchange.Redis, Microsoft.Agents.AI and Pgvector).

## AOT generator behavior

Both Foundgine generators are intentionally **not** separate NuGet packages and are not runtime dependencies. They are packaged under the NuGet analyzer path and are invoked by the consuming project's build when applicable:

```text
NuGet install
    ↓
Foundgine.Providers
    ├── runtime provider assemblies (Providers, Orm, EntityFrameworkCore)
    ├── analyzers/dotnet/cs/Foundgine.Providers.Aot.Generator.dll
    └── analyzers/dotnet/cs/Foundgine.Providers.Orm.Generator.dll
                 ↓
          consumer build
                 ↓
          generated C#
                 ↓
          compiled application
```

Neither generator runs continuously at application runtime or should be deployed as an application runtime assembly. `dotnet publish` may invoke it during compilation, but the deployed application contains the compiled generated result, not the generator itself.

## What is expected from the consumer

Install this package when you need one or more concrete providers. Configure the provider-specific dependencies (for example a database connection or external service), compose your semantic model and authorization policy, and register `Foundgine.Runtime`. The package does not automatically know your domain, database schema, credentials, tenancy rules or business authorization policy.

For AOT and ORM map generation, no separate generator installation or package reference is required when `Foundgine.Providers` is referenced normally.

## Install

```bash
dotnet add package Foundgine.Providers --version 3.5.0
```

## Typical application stack

`Foundgine.Core` defines the semantic contracts → `Foundgine.Runtime` controls execution → `Foundgine.Providers` connects the plan to concrete infrastructure. Add `Foundgine.Extensions` only when the application needs its optional framework integrations such as Hot Chocolate.


## Foundgine Gateway

The optional ASP.NET Core gateway facade is included in this package under `Foundgine.Providers.Gateway`. It exposes capability/semantic discovery, protected semantic read and mutation workflows, opaque approval handles, execution status, replayable SSE notifications, provider lifecycle hooks, and diagnostics. Its default event and approval stores are process-local development implementations; production hosts must provide durable distributed adapters. See [`Gateway/README.md`](Gateway/README.md) for the HTTP contract, event-store requirements, AOT serialization limits, security requirements, sample host, and tests.


## Bundled adapters (separate projects, one package)

- [`Foundgine.Providers.Redis`](../Foundgine.Providers.Redis/README.md): shared warrant replay protection and MCP session storage using atomic Redis operations (Redis, Valkey, Garnet).
- [`Foundgine.Providers.AgentFramework`](../Foundgine.Providers.AgentFramework/README.md): Microsoft Agent Framework adapter exposing governed Foundgine tools.
- [`Foundgine.Providers.PostgresVector`](../Foundgine.Providers.PostgresVector/README.md) and [`Foundgine.Providers.Elasticsearch`](../Foundgine.Providers.Elasticsearch/README.md): lexical-grounding candidate sources.


## Open-intent transport adapters

The provider package includes reusable transport adapters for an application-owned `IFoundgineIntentHandler`:

- `Foundgine.Providers.Tools.Http.FoundgineIntentEndpoints` maps the ASP.NET Core `/intent`, `/intent/explain`, and `/intent/capabilities` routes.
- `Foundgine.Providers.Tools.MCP.FoundgineIntentMcpTools` exposes the `foundgine_intent` MCP tool.

Both adapters pass the host-authenticated `ClaimsPrincipal` to the application handler. They do not parse application identity from intent payloads, implement semantic authorization, or depend on a domain-specific service. GraphQL uses the corresponding resolver in `Foundgine.Extensions.GraphQL`.

For an HTTP-hosted MCP server, call `services.AddFoundgineIntentHttpPrincipal()` to register the default `IFoundgineIntentPrincipalProvider`. A non-HTTP MCP host can register its own principal provider (for example, one backed by an authenticated MCP session) without changing the MCP tool adapter.

### PostgreSQL version lifecycle and mutation recovery

`PostgresFoundgineVersionLifecycleCoordinator` and `PostgresMutationExecutionLedger` provide shared, primary-backed coordination for multi-replica deployments. Apply `PostgresFoundgineVersionLifecycleMigrator.Apply(dataSource)` and `PostgresMutationExecutionLedgerMigrator.Apply(dataSource)` before enabling these features. Register the coordinator with Runtime and configure `PostgresMutationExecutionLedger` as `IMutationExecutionLedger`. Both must target the writable PostgreSQL primary. The ledger uses durable create plus optimistic compare-and-set updates; unresolved records can be swept by `MutationRecovery` without reopening admission to a retiring version. Keep the original version's provider/reconciler resources available until all `STARTED` and `IN_DOUBT` records are resolved. See `docs/security/versioned-mutation-fencing.md` for current identity limitations and recovery rules.
