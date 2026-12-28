# Foundgine Temporal integration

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

Optional durable orchestration for Foundgine, inside `Foundgine.Extensions`. Applications that never call
`AddFoundgineTemporal*` never connect to Temporal (the client connects lazily).

## Division of responsibility

| Component | Responsibility |
|---|---|
| EventStore (`Foundgine.Providers`) | Stores business events |
| Outbox (`Foundgine.Providers`) | Reliably hands committed events to infrastructure (at-least-once) |
| **Temporal (this folder)** | Orchestrates long-running processes: retries, timers, approvals, compensation |
| Foundgine runtime / gateway execution | Authorizes and executes every data operation |

## Reused from Foundgine.Providers

- `IFoundgineOutboxPublisher` — `FoundgineTemporalOutboxPublisher` is the dispatcher's publisher; the outbox message id
  becomes the workflow business key, so redelivery is absorbed.
- `IFoundgineProvider` / `FoundgineProviderKind.Workflow` — `FoundgineTemporalProvider` declares
  DurableExecution, WorkflowSignals, WorkflowQueries, Retry, TenantIsolation.
- `AddFoundgineOutboxDispatcher` — keeps the outbox's retry and dead-letter handling in front of Temporal.
- `IFoundgineGatewayExecution` / `ISecurityExecutionContextProvider` — operations call these inside activities.

## Model

A process is a `FoundgineProcessDefinition`: ordered steps, each a named `IFoundgineTemporalOperation`, with optional
compensation and an optional approval gate. `FoundgineProcessWorkflow` runs any definition. Clients pick a process by
name; they cannot submit operations.

A grounded `WorkflowIntentComposer.Plan` can be adapted with `FoundgineTemporalPlanMapper`. The mapper requires a
host-owned `IFoundgineTemporalPlanBindingResolver`; each grounded subworkflow must be explicitly mapped to a registered
Temporal operation (and, where needed, compensation operation, approval gate and integration). It never derives an
operation name from a model, service or subworkflow name. Grounded provenance—domain, subworkflow/version, business
service, dependencies, capabilities, required claims and metadata fingerprint—is carried into the activity context.
The plan's domain metadata snapshots are pinned on the process definition and rechecked against worker discovery before
any step executes; stale plans fail closed. The overload accepting `FoundgineYamlFederatedWorkflow` also retains the
compiled workflow declaration—including participating domains, execution/combine policy, subject identity/capability,
step limit and output projection—in the process and activity context. The host registers that compiled workflow with `AddFederatedWorkflow`. At invocation time,
`StartFederatedAsync` accepts a grounded plan, maps each grounded subworkflow through the host-owned resolver, and starts
the generic `foundgine.process` workflow with those dynamic steps. The caller cannot submit operation names or bindings.

For a federated workflow, each operation returns a JSON `FoundgineFederatedCapabilityOutput` envelope containing
`domain`, `capability`, `metadataFingerprint`, `identityProperty`, and `rows`. The identity property must match the
anchor compiled from the federation YAML. After all planned activities succeed, the deterministic
`FoundgineFederatedOutputStitcher` joins rows by that canonical identity, applies the declared `intersect`, `union`, or
`merge` policy, and projects the configured output fields. A field whose capability was not part of the derived plan is
returned as `null`; the workflow does not invent or execute unrequested capabilities. The final JSON array is placed in
`FoundgineProcessResult.Outputs` under the configured output entity name. The application host owns the resolver and
operation registrations; generic plan mapping, identity validation and stitching remain reusable Temporal integration behaviour.


### Registering a YAML-derived federated workflow

The host can compile the federation extension with `FoundgineYamlFederationCompiler.Compile(compilation)` and register a
selected declaration with `AddFederatedWorkflow(federationPlan, workflowName, workflowVersion, resolver)`. For the
Customer360 sample, the generated C# catalog already projects its enterprise manifest, relationship anchors and
`workflows/customer-health.yaml` into that runtime declaration:

```csharp
services.AddFoundgineTemporalWorker()
    .AddFederatedWorkflow(federationPlan, workflowName, workflowVersion, capabilityBindings)
    .AddDomainApi("crm", new Uri("http://localhost:4801/"))
    .AddDomainApi("finance", new Uri("http://localhost:4802/"))
    .AddDomainApi("support", new Uri("http://localhost:4803/"));
```

The resolver is application-owned and maps grounded domain capabilities to registered Temporal operations. The request
path first retrieves trusted domain metadata, composes and validates the user's intent with `WorkflowIntentComposer`,
then calls `IFoundgineWorkflowStarter.StartFederatedAsync` with the resulting plan. Do not accept a caller-supplied plan
or operation binding from an untrusted HTTP request; compose it inside the authenticated application host.

A capability operation serializes its rows in this envelope shape (the identity property comes from the compiled YAML
anchor for that domain):

```json
{
  "domain": "finance",
  "capability": "FindOverdueInvoices",
  "metadataFingerprint": "<pinned-domain-fingerprint>",
  "identityProperty": "CustomerNumber",
  "rows": [
    { "CustomerNumber": "C-100", "OverdueBalance": 125.50 }
  ]
}
```

The Temporal workflow verifies the envelope against the grounded step and YAML anchor before joining. A stale fingerprint,
wrong capability, unknown identity anchor, duplicate identity row, or malformed result fails the process rather than
silently producing a partial join.

## Security notes

- Workflow input carries tenant and initiator ids only, never warrants. The worker re-mints authority through
  `IFoundgineTemporalSecurityContextFactory` for every activity attempt and for every Foundgine call inside it (warrants are single-use).
- Workflow ids are `{prefix}/{tenant}/{process}/{key}` built from the authenticated tenant; HTTP routes cannot address
  another tenant's workflow.
- The approval endpoint stamps `DecidedBy` from the trusted context; protect it with `ApprovalPolicy`.
- Run the API and worker as separate processes. `AddFoundgineTemporalWorker` replaces `ISecurityExecutionContextProvider`
  with an activity-scoped one.
- Workflow payloads live in Temporal history: keep them small and free of secrets; configure a payload codec
  (encryption) for regulated data.

## HTTP

```
POST /foundgine/workflows/{process}              { "businessKey": "...", "payload": { ... } }  -> 202
GET  /foundgine/workflows/{process}/{key}
POST /foundgine/workflows/{process}/{key}/decision { "step": "approve", "approved": true }
POST /foundgine/workflows/{process}/{key}/cancel
```

## Local development

The repository currently contains integration sketches under `samples/Foundgine.Extensions.Temporal`; they are not standalone hosts. Their `Program.cs` files contain placeholder registrations for application-owned runtime, semantic model, persistence, event-store, outbox and gateway services. Complete those registrations and a local infrastructure setup before attempting to run them. See the sample README for the status and configuration notes.

## With Keycloak

`AddFoundgineKeycloakWarrants(...).UseForTemporalWorker()` supplies the worker's `IFoundgineTemporalSecurityContextFactory`, and
`AddFoundgineKeycloak(...).AddRolePolicy("workflow-approver", ...)` protects the approval endpoint. See `Keycloak/README.md`, including the Keycloak Admin operations for customer onboarding (`AddKeycloakAdminOperations()`).


## Workflow domain metadata discovery

Register each domain API on the worker host. These addresses are trusted host configuration; they are never accepted from an Open Intent request:

```csharp
services.AddFoundgineTemporalWorker()
    .AddDomainApi("CRM", new Uri("https://crm.internal/"))
    .AddDomainApi("ERP", new Uri("https://erp.internal/"));
```

At workflow start, `foundgine.domain-metadata.discover` retrieves the catalogues and records their immutable snapshots in Temporal history. An integration-backed `FoundgineProcessStep` declares its `Integration` identifier. Its operation must return `FoundgineOperationResult` with an `ActivityMetadataEnvelope` created against the discovered domain snapshot. The workflow validates the envelope, fingerprint, metadata version and every referenced contract before accepting the activity result.

The Temporal extension remains domain-agnostic. Federation samples can place their generic domain capability activity in a separate integration assembly (for example `Foundgine.Federation.Temporal`) and map all grounded capabilities to one host-registered operation. That integration assembly owns domain endpoint registrations and a service-credential provider; credentials and endpoint URLs must not be supplied in workflow input. Read-only capability activities should not register compensation operations.

## MCP and GraphQL

Both take tenant and subject only from the host `ISecurityExecutionContextProvider`. Authenticate the transport.

```csharp
services.AddFoundgineTemporal();
services.AddMcpServer().WithHttpTransport()
    .AddFoundgineTemporalTools(canDecide: caller => IsApprover(caller));

services.AddGraphQLServer()
    .AddQueryType(d => d.Name("Query"))
    .AddMutationType(d => d.Name("Mutation"))
    .AddFoundgineTemporalGraphQL(canDecide: caller => IsApprover(caller));
```

MCP tools: `foundgine_workflow_start`, `_status`, `_cancel`, `_decide`. GraphQL fields: `startWorkflow`, `workflowStatus`, `cancelWorkflow`, `decideWorkflow`. Without `canDecide` the decision tool and field do not exist. The workflow still stops the initiator approving their own step unless that step allows it. `IsApprover` is your own rule.

### Open workflow intent

Register an `IFoundgineWorkflowIntentPlanner` to ground an intent into a plan for a federated workflow. Then turn it on per protocol:

```csharp
app.MapFoundgineWorkflowIntents();                        // HTTP
mcp.AddFoundgineTemporalTools(acceptIntents: true);       // foundgine_workflow_intent
graphql.AddFoundgineTemporalGraphQL(acceptIntents: true); // submitWorkflowIntent
```

For the data intent, `MapFoundgineIntentEndpoints("/foundgine/intent")` serves it beside the gateway routes.
