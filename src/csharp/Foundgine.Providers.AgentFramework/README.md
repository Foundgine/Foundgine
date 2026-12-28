# Foundgine.Providers.AgentFramework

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

Microsoft Agent Framework (MAF) adapter for Foundgine. It gives a MAF agent the Foundgine semantic execution boundary as its **only** data access: the agent proposes intent, Foundgine decides what is allowed and executes it.

> Status: separate packable project, not in `Foundgine.sln`, not build-verified or released. Overview with the Java LangChain4j and Spring Boot integrations: [Agent and framework integrations](../../../docs/wiki/agent-framework-integrations.md).

## What is in this package

- `FoundgineAgentTools` (`Tools`) — the model-facing tools, as Microsoft.Extensions.AI `AITool`s.
- `FoundgineAgentFactory` (`Agents`) — builds a MAF `ChatClientAgent` over those tools.
- `AddFoundgineAgentFramework()` (`Hosting`) — DI registration, including a keyed scoped `AIAgent`.
- `FoundgineAgentFrameworkProvider` (`Hosting`) — declares a Foundgine `Agent` provider (`foundgine.maf.agent`) for gateway discovery and startup negotiation.

## Tools

| Tool | Purpose | Gated |
|---|---|---|
| `foundgine_capabilities` | Discover the semantic surface visible to the current caller | no |
| `foundgine_query_semantic` | Run a structured, provider-neutral read intent | no |
| `foundgine_query` | Natural-language / open intent (only when lexical grounding is registered) | no |
| `foundgine_mutation_dry_run` | Validate and authorize a mutation; returns `planFingerprint` and effects | no |
| `foundgine_mutation_execute` | Execute a dry-run mutation | **MAF human approval** |

Mutation tools are **off by default** (`EnableMutations = false`).

## Namespaces

| Folder | Namespace | Contents |
|---|---|---|
| `Hosting/` | `Foundgine.Providers.AgentFramework.Hosting` | `AddFoundgineAgentFramework`, `FoundgineAgentFrameworkOptions`, `FoundgineAgentFrameworkProvider` |
| `Tools/` | `Foundgine.Providers.AgentFramework.Tools` | `FoundgineAgentTools` |
| `Agents/` | `Foundgine.Providers.AgentFramework.Agents` | `FoundgineAgentFactory`, `FoundgineAgentInstructions` |

## Use

```csharp
using Foundgine.Providers.AgentFramework.Hosting;
using Microsoft.Agents.AI;

builder.Services.AddFoundgine(/* semantic model, providers */);
builder.Services.AddSingleton<ISecurityExecutionContextProvider, HttpContextSecurityProvider>(); // host-owned
builder.Services.AddSingleton<IChatClient>(/* any Microsoft.Extensions.AI chat client */);

builder.Services.AddFoundgineAgentFramework(o =>
{
    o.AgentName = "orders";
    o.EnableMutations = true; // optional; execution is always approval-gated
});

// per request / scope
var agent = scope.ServiceProvider.GetRequiredKeyedService<AIAgent>("orders");
var session = await agent.CreateSessionAsync();
var response = await agent.RunAsync("Which purchase orders are overdue?", session);
```

Without DI: `FoundgineAgentFactory.Create(chatClient, tools, options)`.

## Security model

- **Identity is host-owned.** Every tool call resolves `ISecurityExecutionContextProvider` at call time and fails closed if it returns `null`. The model cannot supply tenant, subject, audience, warrant or authorization context.
- **A model cannot approve its own plan.** There is no model-callable `approve` tool. `foundgine_mutation_execute` is wrapped in `ApprovalRequiredAIFunction`, so MAF pauses the run and returns an approval request for the host/user to answer.
- **Approver identity is not model input.** On approval, Foundgine records the host-resolved subject as `approvedBy`.
- **Plan binding.** `execute` re-plans the mutation and rejects it unless `planFingerprint` matches the dry run; `ExecuteApprovedAsync` then re-authorizes before any provider work.
- **Scoped lifetime.** Tools and the agent are scoped so a per-request security context is never captured by a singleton.

Foundgine retrieval and approval are not authorization: this adapter changes the transport, not the authority model.

## Handling approvals

When a run needs approval, the `AgentResponse` contains an approval request content item (named `FunctionApprovalRequestContent` or `ToolApprovalRequestContent` depending on the MAF release). Show the call to the user, then send back `request.CreateResponse(approved)` as a user message on the same session. See the MAF "function tools with human-in-the-loop approvals" guide.

## Install

```bash
dotnet add package Foundgine.Providers   # includes this integration
```
