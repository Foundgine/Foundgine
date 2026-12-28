# Foundgine.Extensions.GraphQL.HotChocolate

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

`Foundgine.Extensions.GraphQL.HotChocolate` is the query-side Hot Chocolate GraphQL adapter for Foundgine.

## What is in this package

- `GraphQLSchemaAdapter` — exposes/bridges Foundgine semantic schema information.
- `GraphQLSchemaDescriptor` — schema description support.
- `HotChocolateSemanticAdapter` — converts GraphQL selections into Foundgine semantic requests.
- `GraphQLVariableCoercer` — variable/value coercion at the GraphQL boundary.
- `GraphQLDirectiveEvaluator` — directive handling.
- `GraphQLResultShape` — GraphQL result-shape information.
- `GraphQLAdapterError` — adapter-level errors.

## Boundary

```text
GraphQL selection
      ↓
Foundgine.Extensions.GraphQL.HotChocolate
      ↓
provider-independent semantic intent
      ↓
Foundgine runtime
```

This package translates GraphQL. It does not itself implement the secure Foundgine execution boundary.

For secure query execution, add `Foundgine.Extensions.GraphQL.HotChocolate.HotChocolate.Execution`.

## Install

```bash
dotnet add package Foundgine.Extensions   # includes this integration
```

## HTTP endpoint

`MapFoundgineGraphQL` maps a bearer-authenticated `POST /graphql` onto the secure query (and optionally mutation) executors. It fails closed: list every query root field and the roles allowed to start there, and add an `Authorize` rule for anything claim-based.

```csharp
app.MapFoundgineGraphQL(o =>
{
    o.QueryRootRoles["order"] = ["manager", "customer"];
    o.QueryRootRoles["orderLine"] = ["manager"];   // customers read lines only through their orders
    o.Authorize = ctx => ctx.User.IsInRole("customer") && ctx.User.FindFirst("customer_id") is null
        ? new GraphQLAdapterError("FORBIDDEN", "A customer_id claim is required.", Category: "FORBIDDEN")
        : null;
    // o.AllowMutations = true;   // needs a registered FoundgineGraphQLMutationExecutor
});
```

A missing or invalid token returns HTTP 401; an authenticated caller who is not permitted gets a GraphQL error. Claims used for authorization must come from the validated token, never from a GraphQL argument. Requires `using Foundgine.Extensions.GraphQL.Http;`.

## Open intent resolver

`FoundgineIntentGraphQLResolver` is a reusable Hot Chocolate query type. Register it with `AddGraphQLServer().AddQueryType<FoundgineIntentGraphQLResolver>()`. It exposes the `foundgineIntent(intent: Any, mode: String)` field and delegates to the application's `IFoundgineIntentHandler`.

The resolver obtains the authenticated `ClaimsPrincipal` through `IFoundgineIntentPrincipalProvider`; it never accepts caller, tenant, role, warrant, or authorization predicates as GraphQL arguments. For an ASP.NET Core host, register `AddFoundgineIntentHttpPrincipal()`. Non-HTTP hosts can supply their own principal provider.

```graphql
query Intent($intent: Any!) {
  foundgineIntent(intent: $intent, mode: "execute")
}
```

The application handler performs semantic resolution and authorization. GraphQL translates the result into the GraphQL response and does not implement a second planner or policy.

ASP.NET Core registration:

```csharp
services.AddFoundgineIntentHttpPrincipal();
services.AddGraphQLServer().AddQueryType<FoundgineIntentGraphQLResolver>();
app.MapGraphQL("/graphql");
```

## Mutations

If the application registers an `IFoundgineMutationDispatcher`, add `FoundgineIntentMutationGraphQLResolver` to expose `foundgineMutation(mutation: Any!)`:

```csharp
services.AddGraphQLServer()
    .AddQueryType<FoundgineIntentGraphQLResolver>()
    .AddMutationType<FoundgineIntentMutationGraphQLResolver>();
```

The dispatcher receives the command body and the authenticated principal. It owns which commands exist and how approvals work.
