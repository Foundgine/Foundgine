# Foundgine Temporal Worker Host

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

This module is the optional Temporal Java SDK hosting boundary. The framework-neutral
`foundgine-core` and `foundgine-extensions` process engine remain free of Temporal SDK
imports. The host adapts `FoundgineProcessWorkflow` to Temporal workflow/activity APIs.

## Included adapter

- `TemporalFoundgineProcessContract`: workflow start, approval signal, and status query.
- `TemporalFoundgineProcessWorkflow`: deterministic adapter for the existing process engine;
  activity calls are recorded by Temporal, approval waits use `Workflow.await`, and
  compensation runs in a detached cancellation scope; Temporal cancellation is translated into
  the framework-neutral cancellation path so compensation completes before the workflow reports
  its native cancelled outcome.
- `TemporalFoundgineActivityContract` / `TemporalFoundgineActivities`: activity boundary for
  host-owned domain metadata discovery and operation execution. The operation adapter bridges
  Temporal's activity cancellation token into Foundgine's `CancellationToken`, so providers can
  interrupt physical work through registered cancellation callbacks.
- `FoundgineTemporalProcessWorkerModule`: registers the workflow and configured activities.
- `TemporalFoundgineWorkflowClient`: implements the SDK-independent `IFoundgineWorkflowClient`
  seam, including deterministic duplicate-start policy, status mapping, approval signals, and
  graceful cancellation.
- `FoundgineTemporalWorkerModule`: ServiceLoader boundary used by the executable worker host.
- `FoundgineTemporalCliMain`: operator commands to start, query, and approve processes.
- `FoundgineTemporalCliProcessStarter`: application-owned ServiceLoader boundary for starting
  a catalog process without allowing the CLI caller to submit executable step definitions.

## Host application registration

The application owns construction of its domain catalog, metadata HTTP client, operation
implementations, and trusted security-context factory. It should create a
`TemporalFoundgineActivities` instance and expose a `FoundgineTemporalWorkerModule` using
`FoundgineTemporalProcessWorkerModule` from its own ServiceLoader provider. The host must
resolve `tenantId` and `initiator` from trusted authentication before starting a workflow;
never accept these authority-bearing values from an agent's business-intent payload.

For federated workflows, register the already-compiled `FoundgineYamlFederationPlan` with
`FoundgineProcessCatalog.addFederatedWorkflow(plan, workflowName, workflowVersion, resolver)`.
The resolver is host-owned and maps each grounded `IntentComposition.Step` to an explicit
`FoundgineTemporalOperationBinding`; operation names are never derived from capability names.
At invocation time call `FoundgineWorkflowStarter.startFederated(...)` with the compiled
`IntentComposition.Plan`. The mapper checks dependency order and pinned metadata fingerprints,
and carries the YAML identity anchors, domain provenance, capabilities, and required claims into
the activity request. The workflow stitches the capability result envelopes using those compiled
anchors and output-field declarations. Do not create a second Java federation YAML model or
restate workflow/identity/output contracts in application code.

The workflow input contains identifiers and business payload only. Do not put bearer tokens,
warrants, signing keys, or other credentials in workflow history. The process definition is
resolved by the host from `FoundgineProcessCatalog`; a caller selects a process name and cannot
supply arbitrary operation names or workflow steps.

## Run

Build from `src/java` with JDK 27 and Maven 3.x:

Build the generic worker module first:

```powershell
mvn -pl foundgine-temporal-worker -am package
```

The worker artifact contains the Temporal SDK and Foundgine adapter dependencies, but it does
not contain an application-specific worker module, process catalog, operation implementations,
or CLI starter. Therefore it is not a standalone runnable application. The application must
package its provider implementations and runtime dependencies with this module, preserving
`META-INF/services` entries with Maven Shade's `ServicesResourceTransformer`, and set
`com.foundgine.temporal.worker.FoundgineTemporalWorkerMain` as its main class.

Run that application-built executable:

```powershell
$env:TEMPORAL_TARGET = "127.0.0.1:7233"
$env:TEMPORAL_NAMESPACE = "default"
$env:FOUNDGINE_TASK_QUEUE = "foundgine-workflows"
$appJar = ".\my-foundgine-app\target\my-foundgine-app-all.jar"
java -jar $appJar
```

The worker fails fast when no application `FoundgineTemporalWorkerModule` is registered.
Use `java -jar $appJar --help` for worker settings. A Temporal server must be running and reachable.

The same application executable exposes operator commands:

```powershell
# Start a named process from the application's server-side process catalog.
java -jar $appJar start `
  --process "order-fulfilment" --business-key "order-1042" --payload .\order-payload.json

# Query state and deliver a human approval/rejection signal.
java -jar $appJar status --workflow-id "..."
java -jar $appJar approve `
  --workflow-id "..." --step "release-order" --approved true --decided-by "operator-id"
```

`start` requires exactly one application `FoundgineTemporalCliProcessStarter` ServiceLoader
provider. The provider must have a public no-argument constructor and is registered in
`META-INF/services/com.foundgine.temporal.worker.FoundgineTemporalCliProcessStarter`. It is
responsible for resolving tenant and initiator from trusted host identity, looking up the named
process in `FoundgineProcessCatalog`, then use `TemporalFoundgineWorkflowClient` with
`FoundgineWorkflowStarter` to start the resulting `FoundgineProcessInput`. It must not trust
tenant or initiator values in the payload.

The worker uses the parallel ServiceLoader contract
`META-INF/services/com.foundgine.temporal.worker.FoundgineTemporalWorkerModule`. Since
`FoundgineTemporalProcessWorkerModule` requires configured activity services, an application
provider should implement `FoundgineTemporalWorkerModule` with a no-argument constructor and
create/delegate to `FoundgineTemporalProcessWorkerModule` from `register(Worker)`. `status`
and `approve` use `TEMPORAL_TARGET` and `TEMPORAL_NAMESPACE`; approval identity is supplied by
`--decided-by` or `FOUNDGINE_OPERATOR`. The CLI is an operator interface, not an authentication
system; protect its execution environment and credentials.

PostgreSQL and Kafka integrations are supplied by application operations and are not implied
by starting this worker.

## Verification status

The source adapter, operator CLI, ServiceLoader start seam, and Maven module wiring are present.
XML parsing and repository archive integrity were checked in the available environment. A Maven
compile/test and live Temporal, PostgreSQL, or Kafka run have **not** been performed here; run
them with JDK 27, Maven 3.x, and network access before treating this integration as verified.
Activity cancellation-token delivery also depends on a Temporal Server version that supports
that SDK feature.
