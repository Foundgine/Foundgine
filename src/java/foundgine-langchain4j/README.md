# foundgine-langchain4j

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

LangChain4j tool adapter for Foundgine (Java). It exposes the tools of a `FoundgineMcpServer` to LangChain4j agents, so a LangChain4j `AiServices` assistant gets Foundgine's governed semantic boundary as its data access instead of SQL or credentials.

The module integrates with LangChain4j `1.0.0`; dependency versions are declared in `pom.xml`.

## What is in the module

`FoundgineLangChain4jTools` (`com.foundgine.langchain4j`) with one public entry point:

```java
Map<ToolSpecification, ToolExecutor> toolMap(FoundgineMcpServer server)
```

Each Foundgine MCP tool becomes a LangChain4j `ToolSpecification` (name, description, string properties and `required` list from the tool's input schema) plus a `ToolExecutor` that calls `server.invoke(...)`.

## Use

```java
FoundgineMcpServer server = FoundgineMcpServer.builder()
        .serverInfo("foundgine", "1.0.0")
        .withReadTools(tools)            // FoundgineMcpTools built with your IFoundgine + security provider
        .build();                        // add .withMutationTools(...) only if you want writes exposed

Assistant assistant = AiServices.builder(Assistant.class)
        .chatModel(model)
        .tools(FoundgineLangChain4jTools.toolMap(server))
        .build();
```

## Security model

- The same boundary as over MCP: tenant and identity come from the host's `ISecurityExecutionContextProvider`, never from the model's arguments.
- Mutation tools exist only if the server was built with them.
- LangChain4j runs tool executors on the calling thread, so thread-bound identity (for example a Spring Security context) is visible to the provider.
- Failures return as text for the model with the same agent-safe messages as MCP. Non-object arguments return `Tool arguments must be a JSON object.`
- Discovery and a successful tool call are not authorization; every call is resolved and authorized by Foundgine.

## Install

```xml
<dependency>
  <groupId>io.foundgine</groupId>
  <artifactId>foundgine-langchain4j</artifactId>
  <version>3.5.0</version>
</dependency>
```

Verify the artifact exists in Maven Central before pinning.

## Tests

`FoundgineLangChain4jToolsTest` under `src/test/java/com/foundgine/langchain4j/`. Build from `src/java/` (see [`BUILDING.md`](../BUILDING.md)).

## See also

[Agent and framework integrations](../../../docs/wiki/agent-framework-integrations.md) · [MCP adapter](../foundgine-providers/src/main/java/com/foundgine/providers/tools/mcp/README.md) · [`foundgine-spring`](../foundgine-spring/README.md) for hosting the MCP endpoint
