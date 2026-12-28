# foundgine-spring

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

Spring Boot auto-configuration for Foundgine (Java). It wires the Foundgine MCP server, an optional MCP HTTP controller and the JPA ORM provider into a Spring Boot application, **secure by default**: nothing is registered until you opt in and supply the host-owned pieces.

The module targets Spring Boot `4.0.0` and Spring Framework `7.0.0`, with dependency versions declared in `pom.xml`.

## What is in the module

| Class | Purpose |
|---|---|
| `FoundgineMcpAutoConfiguration` | Registers `FoundgineMcpTools`, optional `FoundgineMcpMutationTools`, `FoundgineMcpServer`, and (when enabled) the session manager and SSE registry |
| `FoundgineMcpWebAutoConfiguration` | Registers `FoundgineMcpController` when Spring MVC is on the classpath (ordered after the MCP configuration) |
| `FoundgineMcpController` | Streamable-HTTP-style endpoint (default `POST /mcp`); origin checks, optional `Mcp-Session-Id` sessions, optional replayable SSE `GET` |
| `FoundgineJpaAutoConfiguration` | Builds a `FoundgineOrm` from your `FoundgineOrm.Authorization` bean plus any `FoundgineOrmCustomizer` beans |
| `FoundgineOrmCustomizer` | Functional interface to contribute metadata, entities and generated models to the ORM builder |

Registered through `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`; property metadata is in `additional-spring-configuration-metadata.json`.

## Enable MCP

Requires a Foundgine `IFoundgine` bean and a **host-owned** `ISecurityExecutionContextProvider` that reads the authenticated caller. Foundgine never takes identity from the agent.

```properties
foundgine.mcp.enabled=true                 # off by default
foundgine.mcp.path=/mcp                    # default
foundgine.mcp.allowed-origins=https://app.example   # browser Origin allow-list (DNS-rebinding defence)
foundgine.mcp.mutations-enabled=false      # also needs IFoundgineMutations + FoundgineMcpApprovalTokenPolicy beans
foundgine.mcp.sessions-enabled=false       # Mcp-Session-Id sessions (in-memory store by default; supply your own for clusters)
foundgine.mcp.sse-enabled=false            # replayable SSE stream; needs sessions
```

Further tuning properties: `server-name`, `server-version`, `session-idle-minutes` (30), `session-max-lifetime-minutes` (1440), `max-sessions` (10000), `sse-max-streams`, `sse-max-events` (256), `sse-max-bytes`, `sse-heartbeat-seconds` (25), `sse-max-stream-seconds` (3600), `sse-sweep-seconds` (60), `sse-max-open-streams` (5000) and `sse-max-streams-per-principal` (10).

Protect the endpoint with your own authentication (for example Spring Security) **before** the controller runs; a session never replaces authentication.

## Enable the JPA provider

Define a `FoundgineOrm.Authorization` bean (the build fails closed without one, so authorization is never defaulted) and optionally one or more customizers:

```java
@Bean
FoundgineOrmCustomizer<MyCaller> foundgineModel() {
    return b -> b.metadata(GeneratedFoundgineMetadata.build())
                 .entities(GeneratedOrmMaps.entityTypes())
                 .generatedModels(GeneratedJpaModels.create());
}
```

## Install

```xml
<dependency>
  <groupId>io.foundgine</groupId>
  <artifactId>foundgine-spring</artifactId>
  <version>3.5.0</version>
</dependency>
```

Verify the artifact exists in Maven Central before pinning; the publishing configuration includes this module, but configuration is not publication evidence.

## Tests

`FoundgineMcpAutoConfigurationTest` and `FoundgineJpaAutoConfigurationTest` under `src/test/java/com/foundgine/spring/`. Build from `src/java/` (see [`BUILDING.md`](../BUILDING.md)).

## See also

[Agent and framework integrations](../../../docs/wiki/agent-framework-integrations.md) · [MCP adapter](../foundgine-providers/src/main/java/com/foundgine/providers/tools/mcp/README.md) · [Extensions](../../../docs/wiki/extensions.md)
