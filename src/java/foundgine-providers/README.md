# foundgine-providers

<!-- foundgine-intro:start -->
## About Foundgine

[Foundgine](https://foundgine.io/) lets AI or any caller ask your business while your data rules stay in control. It is open source. The server side runs on .NET and Java. This is one part of the [Foundgine repository](https://github.com/Foundgine/Foundgine/blob/main/README.md).

**Start here:** run the [Java starter](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain/README.md).

### What Foundgine can do

The whole project offers the following. This package may provide only part of it; see the [full capability list](https://github.com/Foundgine/Foundgine/blob/main/README.md#capabilities).

- **Describe your business:** Models, fields, relationships and everyday names, in fluent code or YAML (.NET, Java); Semantic model versioning, and versioned runtimes that drain before retiring (.NET, Java); Code and contract generation from YAML (`foundgine-codegen`); you still write entity classes and host the API (Python tool for .NET, Java); Project setup command line (`init`, `generate`) (.NET); Build-time source generators and annotation processing (AOT-friendly) (.NET, Java).
- **Understand a request:** Discover what the current caller may ask for (.NET, Java); Match words to what you described, and ask for clarification instead of guessing (.NET, Java); Optional search-backed matching with Elasticsearch/OpenSearch or PostgreSQL pgvector (.NET, Java); PostgreSQL `pg_search` and Apache AGE retrieval (experimental) (.NET, Java).
- **Control access:** Identity supplied by your application; field, row and tenant rules checked on each request (.NET, Java); Signed, short-lived, single-use warrants with revocation (.NET, Java); Human approval for changes, including a second person (off unless you require it) (.NET, Java); Limits on request size and complexity (.NET, Java); Keycloak sign-in integration (.NET, Java).
- **Read and change data:** Reads with filtering, sorting, paging, related records and totals (support varies by provider) (.NET, Java); Changes with dry run, approved execution, safe retries (idempotency) and recovery (.NET, Java); Data providers: SQL, in-memory, and EF Core (.NET) or JPA (Java) (.NET, Java); Opt-in cache for authorized results, in process or in Redis/Valkey/Garnet (.NET, Java).
- **Connect callers:** HTTP, GraphQL and MCP endpoints (.NET, Java); AI agent integrations: Microsoft Agent Framework (.NET); AI agent and framework integrations: LangChain4j and Spring Boot (Java); Client SDKs that call a Foundgine server (Python, TypeScript, WebAssembly).
- **Run across systems:** Long-running workflows on Temporal, with approval steps (.NET, Java); One answer assembled from several services (federation) (.NET, Java); Event store and outbox for reliable delivery (.NET, Java); Change data capture over Kafka with Debezium (.NET); Records of decisions and audit events you can check (.NET, Java).
<!-- foundgine-intro:end -->

The Java provider artifact contains the concrete Foundgine infrastructure adapters and framework integrations.

Included integrations:

- Redis-compatible shared warrant replay protection and shared MCP session storage (`LettuceReplayBackend` / `LettuceScriptBackend`, optional Lettuce dependency).
- Spring Boot auto-configuration for MCP hosting and JPA (`com.foundgine.spring`).
- LangChain4j tool integration (`com.foundgine.langchain4j`).
- SQL, PostgreSQL, JPA, MCP, event, gateway, retrieval and AOT provider implementations.

Spring Boot and LangChain4j framework APIs are optional Maven dependencies. Add the corresponding framework to the application when using those adapters. Lettuce is optional and is needed only when constructing the Lettuce-backed Redis implementation.

```xml
<dependency>
  <groupId>io.foundgine</groupId>
  <artifactId>foundgine-providers</artifactId>
  <version>3.5.0</version>
</dependency>
```

Guides: [Spring Boot](SPRING-BOOT.md) · [LangChain4j](LANGCHAIN4J.md).


Build and test from `src/java/` with the Java version required by the root POM:

```bash
mvn -f pom.xml clean package
```

## Distributed semantic-version lifecycle

`RedisFoundgineVersionLifecycleCoordinator` implements the runtime lifecycle contract for coordinating admission and
execution leases across replicas. Construct it with the shared `RedisScriptBackend`, the known version set and an
environment-specific prefix:

```java
var coordinator = new RedisFoundgineVersionLifecycleCoordinator(
    new LettuceScriptBackend(commands), Set.of("v1", "v2"), "foundgine:production:");
```

**Fail-closed state.** The first operation on a version writes an `initialized` marker next to its state. If the state is later missing, incomplete or malformed, every operation fails closed rather than treating the version as `ACTIVE`. State names are upper-case and shared with the Java SDK (legacy mixed-case values are still read). Losing the whole dataset, marker included, is not detectable; configure persistence/replication accordingly.


The coordinator uses atomic Lua scripts and Redis `TIME` for lease expiry. Each version gets a SHA-256-derived Redis
Cluster hash tag, so each script's keys share one slot while different versions can be distributed across slots. Admission
closes when retirement begins. Pre-existing leases may renew with their original lease epoch while the version is retiring;
retirement completes only after expired leases are pruned and no live distributed lease remains. Unknown versions and
backend failures fail closed.

This coordinates lease metadata; it does not itself fence a database write. Mutation execution must validate the lease and
fencing token at the write boundary (or through a transactionally enforced provider guard) before committing. Redis
persistence and replication remain operational durability boundaries: this provider does not claim consensus durability
or guaranteed survival of acknowledged state across asynchronous failover. Configure persistence, replication, failover,
monitoring and recovery according to the deployment threat model. Live integration tests run when `FOUNDGINE_REDIS` is set.

### PostgreSQL version lifecycle and mutation recovery

`PostgresFoundgineVersionLifecycleCoordinator` and `PostgresMutationExecutionLedger` provide shared, primary-backed coordination for multi-replica deployments. Apply `PostgresFoundgineVersionLifecycleMigrator.apply(dataSource)` and `PostgresMutationExecutionLedgerMigrator.apply(dataSource)` before enabling these features. Register the coordinator with Runtime and configure `PostgresMutationExecutionLedger` as `IMutationExecutionLedger`. Both must target the writable PostgreSQL primary. The ledger uses durable create plus optimistic compare-and-set updates; unresolved records can be swept by `MutationRecovery` without reopening admission to a retiring version. Keep the original version's provider/reconciler resources available until all `STARTED` and `IN_DOUBT` records are resolved. See `docs/security/versioned-mutation-fencing.md` for current identity limitations and recovery rules.
