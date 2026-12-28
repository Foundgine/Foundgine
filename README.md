<picture>
  <source media="(prefers-color-scheme: dark)" src="docs-site/assets/logo/foundgine-logo.svg">
  <img src="docs-site/assets/logo/foundgine-logo.svg" alt="Foundgine" width="360">
</picture>

[![NuGet Version](https://img.shields.io/nuget/v/Foundgine.Core?label=NuGet%20Version)](https://www.nuget.org/packages/Foundgine.Core/)
[![Unit Tests](https://img.shields.io/github/actions/workflow/status/Foundgine/Foundgine/csharp-build.yml?branch=main&job=unit-tests&label=Unit%20Tests)](https://github.com/Foundgine/Foundgine/actions/workflows/csharp-build.yml)
[![Integration Tests](https://img.shields.io/github/actions/workflow/status/Foundgine/Foundgine/csharp-build.yml?branch=main&job=integration-tests&label=Integration%20Tests)](https://github.com/Foundgine/Foundgine/actions/workflows/csharp-build.yml)
[![Penetration Tests](https://img.shields.io/github/actions/workflow/status/Foundgine/Foundgine/csharp-build.yml?branch=main&job=security-penetration-gate&label=Penetration%20Tests)](https://github.com/Foundgine/Foundgine/actions/workflows/csharp-build.yml)

[![Maven Central Version](https://img.shields.io/maven-central/v/io.foundgine/foundgine-core?label=Maven%20Central)](https://central.sonatype.com/artifact/io.foundgine/foundgine-core)
[![Java Build](https://img.shields.io/github/actions/workflow/status/Foundgine/Foundgine/java-build.yml?branch=main&job=java-build&label=Java%20Build)](https://github.com/Foundgine/Foundgine/actions/workflows/java-build.yml)
[![Java Unit and Integration Tests](https://img.shields.io/github/actions/workflow/status/Foundgine/Foundgine/java-build.yml?branch=main&job=java-postgres-e2e&label=Java%20Unit%20and%20Integration%20Tests)](https://github.com/Foundgine/Foundgine/actions/workflows/java-build.yml)
[![Java Penetration Tests](https://img.shields.io/github/actions/workflow/status/Foundgine/Foundgine/java-build.yml?branch=main&job=java-security-penetration-gate&label=Java%20Penetration%20Tests)](https://github.com/Foundgine/Foundgine/actions/workflows/java-build.yml)

[![Python Version](https://img.shields.io/pypi/v/foundgine?label=PyPI%20Python)](https://pypi.org/project/foundgine)
[![TypeScript Version](https://img.shields.io/npm/v/@foundgine/typescript?label=npm%20Typescript)](https://www.npmjs.com/package/@foundgine/typescript)
[![WASM Version](https://img.shields.io/npm/v/@foundgine/wasm?label=npm%20WASM)](https://www.npmjs.com/package/@foundgine/wasm)

[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/17650/badge)](https://www.bestpractices.dev/projects/17650)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/Foundgine/Foundgine/badge)](https://scorecard.dev/viewer/?uri=github.com/Foundgine/Foundgine)
[![CodeQL](https://github.com/Foundgine/Foundgine/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/Foundgine/Foundgine/actions/workflows/codeql.yml)

# Foundgine
 
## The Governed Execution Layer for Enterprise Applications and AI.

**Applications and AI agents need access to business capabilities. Foundgine provides one governed execution boundary between callers and business systems, keeping identity, permissions, business rules and execution under application control.**

Open source · .NET · Java · AI-ready

> **One controlled boundary for business operations across applications, services and AI agents.**
> The application remains in control of identity, permissions, business rules and execution. AI expresses intent; it never becomes the authority.

```text
Applications            AI agents               Other systems
Web, Mobile, API        LLMs, MCP, Tools        Services, Workflows
        └───────────────────────┼───────────────────────┘
                                ▼
              FOUNDGINE · Governed Execution Layer
      Semantic resolution · Identity context · Authorization
      Execution planning · Provider enforcement · Execution evidence
                                ▼
              Databases · Services · Providers
```

| | What you get |
|---|---|
| **Discover** | Callers ask what is available to them. Seeing a capability does not grant permission to run it. |
| **Execute** | Each request is matched to what you described, authorized, planned and only then run against your data. Ambiguous requests are not guessed. |
| **Stay in control** | Identity and permissions come from your application, never from the prompt or the request. |
| **Define once** | Apps, APIs, GraphQL, MCP, agent tools and workflows share the same meaning and rules. |
| **Require a second person** | For changes that matter, you can require approval before anything is written. This is off by default. |

Foundgine does not replace identity providers or become the owner of business authorization. The host application supplies trusted identity and policy; Foundgine provides the governed execution boundary. Requests that go around it are not checked by it. You describe the capabilities you want to expose; it does not scan your systems and expose them by itself.

## Start here

| You work in | Begin with |
|---|---|
| .NET | [.NET starter](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain/README.md) |
| Java | [Java starter](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain/README.md) |
| Python | [Python sample](https://github.com/Foundgine/Foundgine/blob/main/src/python/examples/secure-agent/README.md) |
| TypeScript | [TypeScript sample](https://github.com/Foundgine/Foundgine/blob/main/src/typescript/examples/secure-agent/README.md) |
| WebAssembly | [WebAssembly sample](https://github.com/Foundgine/Foundgine/blob/main/src/wasm/examples/secure-agent/README.md) |
| YAML and code generation | [code generator guide](https://github.com/Foundgine/Foundgine/blob/main/codegen/README.md) |

The Python, TypeScript and WebAssembly packages are clients: they need a running .NET or Java server.

## Capabilities

### Describe your business

| Capability | Available in |
|---|---|
| Models, fields, relationships and everyday names, in fluent code or YAML | .NET, Java |
| Semantic model versioning, and versioned runtimes that drain before retiring | .NET, Java |
| Code and contract generation from YAML (`foundgine-codegen`); you still write entity classes and host the API | Python tool for .NET, Java |
| Project setup command line (`init`, `generate`) | .NET |
| Build-time source generators and annotation processing (AOT-friendly) | .NET, Java |

### Understand a request

| Capability | Available in |
|---|---|
| Discover what the current caller may ask for | .NET, Java |
| Match words to what you described, and ask for clarification instead of guessing | .NET, Java |
| Optional search-backed matching with Elasticsearch/OpenSearch or PostgreSQL pgvector | .NET, Java |
| PostgreSQL `pg_search` and Apache AGE retrieval (experimental) | .NET, Java |

### Control access

| Capability | Available in |
|---|---|
| Identity supplied by your application; field, row and tenant rules checked on each request | .NET, Java |
| Signed, short-lived, single-use warrants with revocation | .NET, Java |
| Human approval for changes, including a second person (off unless you require it) | .NET, Java |
| Limits on request size and complexity | .NET, Java |
| Keycloak sign-in integration | .NET, Java |

### Read and change data

| Capability | Available in |
|---|---|
| Reads with filtering, sorting, paging, related records and totals (support varies by provider) | .NET, Java |
| Changes with dry run, approved execution, safe retries (idempotency) and recovery | .NET, Java |
| Data providers: SQL, in-memory, and EF Core (.NET) or JPA (Java) | .NET, Java |
| Opt-in cache for authorized results, in process or in Redis/Valkey/Garnet | .NET, Java |

### Connect callers

| Capability | Available in |
|---|---|
| HTTP, GraphQL and MCP endpoints | .NET, Java |
| AI agent integrations: Microsoft Agent Framework | .NET |
| AI agent and framework integrations: LangChain4j and Spring Boot | Java |
| Client SDKs that call a Foundgine server | Python, TypeScript, WebAssembly |

### Run across systems

| Capability | Available in |
|---|---|
| Long-running workflows on Temporal, with approval steps | .NET, Java |
| One answer assembled from several services (federation) | .NET, Java |
| Event store and outbox for reliable delivery | .NET, Java |
| Change data capture over Kafka with Debezium | .NET |
| Records of decisions and audit events you can check | .NET, Java |

## How you describe it
 
Foundgine is open source, for .NET and Java. You write down, in a simple text format called YAML, what your business works with (such as customers and invoices), where that information is kept and who is allowed to do what. Foundgine uses that to check each request and, when an answer needs more than one system, to bring the parts together. A developer still writes some code to connect and run it.
 
Underneath, Foundgine separates application meaning, persistence mapping, authorization and execution from the interfaces and agents that consume them, so you can adopt it incrementally: fluent configuration in C# and Java remains first-class, and the semantic/AI features are optional.
 
## Why Foundgine?
 
Applications commonly duplicate business meaning, query logic, validation and authorization across REST endpoints, GraphQL resolvers, internal services, automation and agent tools. That duplication makes behavior harder to keep consistent and increases the cost of adding another interface.
 
Foundgine provides a configurable boundary where applications define capabilities and their semantics, map them to their persistence and domain environment, and control execution. Interfaces consume that boundary instead of independently implementing its rules.
 
- **Configure meaning, not transport:** define entities, fields, relationships, aliases and capabilities through fluent configuration.
- **Separate concerns:** semantic configuration, persistence mapping, authorization and execution are distinct responsibilities.
- **Use familiar infrastructure:** integrate with existing EF Core, JPA, databases and application architecture; Foundgine is not a mandate to replace them.
- **Reuse across consumers:** application code, supported APIs, GraphQL, MCP and agent integrations can use the same configured capabilities.
- **Adopt incrementally:** start with the operations where a shared execution boundary is useful. The semantic/AI features are optional.
## From YAML to a backend API, a workflow, or both

You do not write a controller, a resolver and an agent tool for every business rule. You describe the business once; Foundgine checks the description and runs it. These samples are trimmed from the Customer 360 sample in [`codegen/input/Customer360/definitions`](codegen/input/Customer360/definitions).

**1. Model.** Say what a Customer is, who owns it, and the everyday words people use for it.

```yaml
models:
- name: Customer
  version: v1
  type: atomic                      # owned by one service
  ownership: {service: crm-api}
  properties:
  - { name: CustomerNumber, type: string }
  - { name: Segment, type: string }
  - { name: ChurnRisk, type: string }
  semantic:
    aliases: [customer, client, account, account holder]
```

**2. Backend API.** Declare the service that owns the model and the database behind it. The database is a reference; credentials stay with your host.

```yaml
services:
- id: crm-api
  persistence: { asset: crm-postgres, dbContext: CrmDbContext }
  owns: [Customer@v1]
  events: { topic: foundgine.api.crm-api.events, publishing: transactional-outbox }
```

**3. Stitching.** A composite model is built from parts that other services own. The service listens to their events, waits for the required parts, then joins them by the declared key. No service reads another service's tables.

```yaml
- id: customer-health-api
  owns: [CustomerHealth@v1]
  composition:
    model: CustomerHealth@v1
    completeness: { timeout: 10m, onTimeout: mark-incomplete }
    parts:
    - { model: Customer@v1,       joinProperty: CustomerNumber }
    - { model: BillingAccount@v1, joinProperty: CustomerNumber }
    - { model: Requester@v1,      joinProperty: AccountNumber, required: false }
```

**4. Workflow.** Or answer the question at request time: declare which field comes from which domain capability. Foundgine plans the steps, calls each domain with the caller's own permissions, and combines the results on Temporal.

```yaml
workflows:
- name: customer-health
  intent: { name: identify_customer_health }
  domains: [crm, finance, support]
  output:
    entity: CustomerHealth
    fields:
    - { name: ChurnRisk,       from: crm.FindAtRiskCustomers.ChurnRisk }
    - { name: OverdueBalance,  from: finance.FindOverdueInvoices.OverdueBalance }
    - { name: OpenTicketCount, from: support.FindOpenTickets.OpenTicketCount }
```

**Where this stands today.** Compiling YAML into the semantic model, generated database schemas and migrations, event-capture configuration, composite projections and the stitched Temporal workflow are implemented in the Customer 360 sample, in Java and C#. Generating complete EF Core or JPA entity classes and a ready-to-run API host from YAML alone is planned work. YAML complements fluent C# and Java configuration; it does not replace it, and it never carries credentials or grants permissions. See [YAML-first configuration](docs/architecture/yaml-configuration-v1.md) and [the platform extension](docs/architecture/yaml-configuration-platform.md).

## Main sample: Customer 360 federation

Customer 360 is the repository's main sample and the clearest way to see the whole platform. Three independently owned services (CRM in C#, Finance in Java, Support in C#) each own their models, vocabulary and database. One question spans all of them:

> "Show me customers at risk of churn who have overdue invoices and open support issues."

- **Each domain owns its truth.** Models, aliases, capabilities, storage and permissions stay in the owning service.
- **One shared identity.** `Customer`, `BillingAccount` and `Requester` are anchored to one canonical customer.
- **Grounded, never guessed.** Words are matched against every domain's vocabulary. Clear requests run; ambiguous ones return `NEEDS_CLARIFICATION` with the options; unknown subjects are `UNSUPPORTED`.
- **Permissions twice.** The federation checks the caller before any domain is called, and each domain re-checks at its own boundary. Claims never come from the request text.
- **Two ways to stitch.** A derived workflow joins the domains' answers at question time on Temporal; a composite `CustomerHealth` model is kept current from events.
- **No dual writes.** Entity row and outbox row are written in one transaction, relayed by Debezium (or an outbox poller) through Kafka into an inbox that ignores repeats.
- **Generated.** Database schemas and migrations, Debezium configs, the sync plan and the C# and Java catalogs come from the YAML; C# and Java must produce byte-identical results on shared scenarios.

```sh
dotnet build src/federation/csharp/Foundgine.Federation.Cli          # conformance host, no infrastructure
docker compose -f src/federation/docker-compose.yml up -d --wait     # PostgreSQL + Kafka
sh src/federation/python/run.sh                                      # migrate, seed, relay, consume, show CustomerHealth
sh src/federation/e2e-temporal.sh                                    # whole federation over Temporal
```

Read the complete explanation in [docs/FEDERATION.md](docs/FEDERATION.md).

## Architecture at a glance
 
```
Application / API / GraphQL / MCP / Agent / Other Consumer
                         │
                         ▼
          Configured Semantic Capabilities
                         │
          Meaning · Mapping · Relationships
                         │
                         ▼
             Resolution and Authorization
                         │
                         ▼
              Plan / Execution Boundary
                         │
                         ▼
        Provider / ORM / Existing Infrastructure
```
 
The application remains responsible for its trusted identity and security context, domain invariants, and policies. Foundgine does not infer authority from caller text, retrieval results, model output or capability discovery. Authorization is applied at the execution boundary.
 
## Security testing

Foundgine ships adversarial test suites and runnable harnesses in both .NET and Java. They check that denied requests stay denied and that protected data does not change. Counts below are test methods in the repository.

### Penetration test suites

| Suite | What it attacks | Tests | Runs in CI | Source |
|---|---|---|---|---|
| **Intent red team** | A low-privilege caller infers hidden data through filters and ordering, confuses the parser with wrong types and metadata keys, reads internals from errors, spoofs identity headers and receives another caller's results under concurrency. | 13 per language | Yes | [.NET](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Tests/IntentRedTeamPenetrationTests.cs) · [Java](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain-advanced/src/test/java/com/foundgine/samples/supplychain/advanced/IntentRedTeamPenetrationTest.java) |
| **Injection corpus** | One shared set of hostile payloads sent through the value, name and identity slots of an intent. | 13 per language | Yes | [.NET](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Tests/IntentInjectionCorpusTests.cs) · [Java](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain-advanced/src/test/java/com/foundgine/samples/supplychain/advanced/IntentInjectionCorpusTest.java) |
| **Semantic boundary suites** | Authorization escalation, tenant bypass, plan tampering, warrant replay, parser limits, secret leakage and provider conformance. | 59 .NET, 63 Java | Yes | [.NET](https://github.com/Foundgine/Foundgine/tree/main/src/csharp/tests/Foundgine.Security.Tests/Penetration) · [Java](https://github.com/Foundgine/Foundgine/tree/main/src/java/foundgine-core/src/test/java/com/foundgine/core/security/penetration) |
| **MCP and GraphQL over HTTP** | Cross-tenant reads, restricted fields, claim injection and unauthorized writes through both transports, against a seeded PostgreSQL database. | 21 (.NET) | Yes | [PenTest sample](https://foundgine.io/samples/pentest/) · [Source](https://github.com/Foundgine/Foundgine/tree/main/src/csharp/benchmarks/AgentEndToEnd/Fixtures/SupplyChain.PenTest) |
| **Live scanners** | MCP protocol fuzzing runs on every build against the running .NET and Java MCP servers. ZAP baseline runs weekly (informational). nmap, the Java ZAP script and the AI agents are run by hand. | n/a | Fuzzing: yes. ZAP: weekly. Others: manual | [Workflow](https://github.com/Foundgine/Foundgine/blob/main/.github/workflows/security.yml) · [Java scripts](https://github.com/Foundgine/Foundgine/tree/main/src/java/security/pentest) |

Each suite is its own CI job. In .NET, the penetration, test and live MCP fuzzing jobs feed `security-penetration-gate`; in Java, the penetration, unit and integration test and live MCP fuzzing jobs feed `java-security-penetration-gate`. The gate fails if any of them fails. A guard script, `tools/ci/verify_security_tests.py`, also fails the build if any security test was skipped or no job ran it.

### Harnesses

| Harness | What it does | How to run | Status |
|---|---|---|---|
| **Java red-team harness** ([`foundgine-redteam`](https://github.com/Foundgine/Foundgine/tree/main/src/java/security/foundgine-redteam)) | Four executable warrant checks: replay, time validity, constraint attenuation and unknown invariants. | See below | Runs pass locally |
| **.NET AI red-team agent** ([`Foundgine.RedTeam`](https://github.com/Foundgine/Foundgine/tree/main/src/csharp/security/Foundgine.RedTeam)) | Starts PostgreSQL and the MCP APIs, then runs a bounded attack catalog against the semantic and execution endpoints. A model is optional; it refuses non-loopback targets. | `Run-Security.ps1` ([README](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/security/Foundgine.RedTeam/README.md)) | Runs pass locally |
| **Strix and PentAGI** ([`tools/security/ai-pentest`](https://github.com/Foundgine/Foundgine/tree/main/tools/security/ai-pentest)) | Two open-source AI pentest agents pointed at the HTTP surface of both samples with identical scope. | [Run log](https://github.com/Foundgine/Foundgine/blob/main/docs/SECURITY-TESTING.md) | Runs pass, [recorded](https://github.com/Foundgine/Foundgine/blob/main/docs/SECURITY-TESTING.md) |

The [chaos and clock harness](https://foundgine.io/topics/testing-evidence-release/#deterministic-testing-harness) and the [Testcontainers CI harness](https://foundgine.io/topics/testing-evidence-release/#testcontainers-integration) are described in the technical overview.

### Run them

```bash
# .NET (from src/csharp)
dotnet test samples/Foundgine.SupplyChain.Advanced/Semantic/Tests/Foundgine.SupplyChain.Advanced.Tests.csproj --filter "FullyQualifiedName~IntentRedTeamPenetrationTests"
dotnet test samples/Foundgine.SupplyChain.Advanced/Semantic/Tests/Foundgine.SupplyChain.Advanced.Tests.csproj --filter "FullyQualifiedName~IntentInjectionCorpusTests"

# Java (from src/java)
mvn -pl samples/foundgine-supply-chain-advanced -am test "-Dtest=IntentRedTeamPenetrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -pl samples/foundgine-supply-chain-advanced -am test "-Dtest=IntentInjectionCorpusTest" "-Dsurefire.failIfNoSpecifiedTests=false"

# Java red-team harness (from src/java; use ; instead of : on Windows)
mvn -pl security/foundgine-redteam -am package
java -cp security/foundgine-redteam/target/classes:foundgine-core/target/classes com.foundgine.security.redteam.RedTeamHarness
```

### What this does and does not show

The red-team and injection suites run in-process against the sample's in-memory provider, so they do not exercise HTTP or SQL. The HTTP suites run against local containers with synthetic data. These are regression tests, not an independent penetration test or audit, and none has been done. See [what is covered and what is not](https://github.com/Foundgine/Foundgine/blob/main/tools/security/intent-boundary/README.md), the [security testing log](https://github.com/Foundgine/Foundgine/blob/main/docs/SECURITY-TESTING.md), and [`SECURITY.md`](https://github.com/Foundgine/Foundgine/blob/main/SECURITY.md) to report a vulnerability.

## Fluent configuration is the primary experience
 
Foundgine's configuration model is designed to be explicit and language-idiomatic in both C# and Java. The semantic model and persistence mapping are configured separately from the domain types and from transport-specific endpoints. Consult the language samples for the exact APIs supported by the current release.
 
- [.NET starter](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain)
- [Java starter](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain)
- [Advanced .NET sample](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain.Advanced/docs/00-Overview-And-Setup.md)
- [Advanced Java sample](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain-advanced/SupplyChain-Advanced-Tutorial.md)
## Use Foundgine without AI
 
Foundgine can be used for semantic query and execution, relationships, provider-backed operations and application interfaces without an LLM, MCP or agent framework. AI integrations are optional adapters that consume capabilities; they do not define application authority.
 
## Existing stack and incremental adoption
 
Foundgine complements rather than universally replaces:
 
- **EF Core and JPA:** ORM integration and provider paths are available; capability maturity and constraints are documented per provider.
- **GraphQL:** adapters are available for Hot Chocolate (.NET) and GraphQL Java.
- **Databases and providers:** use supported provider paths and existing infrastructure; see the provider catalogue.
- **Identity and authorization:** host/application supplies trusted execution context and policy. Foundgine is not an identity provider or authorization server.
- **Workflow and agent frameworks:** optional integrations, including Temporal and agent-framework adapters, are documented separately.
Adopt it around a selected capability, validate behavior and operational fit, then expand as appropriate. Do not assume every existing application or operation needs to move behind Foundgine.
 
## Examples and comparisons
 
- **Starter applications:** [.NET](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain) · [Java](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain)
- **Advanced semantic and security examples:** [.NET](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain.Advanced/docs/00-Overview-And-Setup.md) · [Java](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain-advanced/SupplyChain-Advanced-Tutorial.md)
- **Conventional stack comparisons:** [.NET — Hot Chocolate and EF Core](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.Comparison/README.md) · [Java — Spring](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-comparison/README.md)
- [Alias grounding example](https://github.com/Foundgine/Foundgine/blob/main/docs/ALIAS-EXAMPLE.md) · [Grounding decisions](https://github.com/Foundgine/Foundgine/blob/main/docs/GROUNDING-DECISIONS.md)
Comparisons are workload-specific. Foundgine does not claim to replace every ORM, API framework or provider, nor that it is universally faster or inherently more secure than every alternative.
 
## Documentation
 
| Goal | Resource |
|---|---|
| Product overview | [What is Foundgine?](https://foundgine.io/what-is-foundgine) |
| Get running | [Getting started](https://github.com/Foundgine/Foundgine/blob/main/docs/GETTING-STARTED.md) |
| Understand boundaries | [Architecture](https://github.com/Foundgine/Foundgine/blob/main/docs/ARCHITECTURE.md) · [Authorization](https://github.com/Foundgine/Foundgine/blob/main/docs/AUTHORIZATION.md) · [Security](https://github.com/Foundgine/Foundgine/blob/main/docs/SECURITY.md) |
| Browse concepts and features | [Wiki](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/index.md) |
| Choose persistence and providers | [Provider catalogue](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/providers.md) · [ORM providers](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/orm-providers.md) |
| Configure extensions | [Extensions](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/extensions.md) |
| Integrate agents and MCP | [AI agents and MCP](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/agents-mcp.md) · [Framework integrations](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/agent-framework-integrations.md) |
| Client SDKs | [TypeScript, Python and WebAssembly](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/client-sdks.md) |
| Packages | [Package guide](https://github.com/Foundgine/Foundgine/blob/main/docs-site/packages) |
| Testing and evidence | [Testing](https://github.com/Foundgine/Foundgine/blob/main/docs/TESTING.md) · [Benchmarks](https://foundgine.io/agent-benchmark/) · [PenTest](https://foundgine.io/samples/pentest/) |
| Declarative platform compiler | [Platform contracts, registries, compiler and generated workflow plans](https://github.com/Foundgine/Foundgine/blob/main/src/platform/README.md) · [Workflow domain metadata](https://github.com/Foundgine/Foundgine/blob/main/src/platform/WORKFLOW-DOMAIN-METADATA.md) |
| Website | [Foundgine documentation site](https://foundgine.io/) |
 
## Development
 
```
cd src/csharp && dotnet build Foundgine.sln && dotnet test Foundgine.sln
cd src/java && mvn -U clean verify -Dgpg.skip=true
python3 -m pip install -r src/platform/requirements.txt && sh src/platform/run.sh
```
 
See [testing](https://github.com/Foundgine/Foundgine/blob/main/docs/TESTING.md), [PostgreSQL E2E](https://github.com/Foundgine/Foundgine/blob/main/docs/POSTGRES-E2E.md) and [changelog](https://github.com/Foundgine/Foundgine/blob/main/CHANGELOG.md) for prerequisites and verification details.
 
## AI and discovery files
 
- [`llms.txt`](https://github.com/Foundgine/Foundgine/blob/main/llms.txt): concise discovery and canonical links
- [`llms-full.md`](https://github.com/Foundgine/Foundgine/blob/main/llms-full.md): extended technical context
- [`CONTRIBUTING.md`](https://github.com/Foundgine/Foundgine/blob/main/CONTRIBUTING.md): contributor guidance for this repository
- [`docs/AI-AGENT.md`](https://github.com/Foundgine/Foundgine/blob/main/docs/AI-AGENT.md): runtime AI integration and security boundary
- [`AGENTS.md`](https://github.com/Foundgine/Foundgine/blob/main/AGENTS.md): build, test and architecture rules for AI coding agents
- [`REPO-MAP.md`](https://github.com/Foundgine/Foundgine/blob/main/REPO-MAP.md) and [`repo-index.json`](https://github.com/Foundgine/Foundgine/blob/main/repo-index.json): directory map and complete file list
- [`docs/AI-ACCESS.md`](https://github.com/Foundgine/Foundgine/blob/main/docs/AI-ACCESS.md): clone, zip, raw files, GitMCP, DeepWiki, Context7 and crawler policy
- Hosted indexes: [GitMCP](https://gitmcp.io/Foundgine/Foundgine) · [DeepWiki](https://deepwiki.com/Foundgine/Foundgine) · [Context7](https://context7.com/foundgine/foundgine)
## License
 
Apache License 2.0.

## Runtime capabilities

- [Versioned runtime lifecycle](docs/VERSIONED-RUNTIME-LIFECYCLE.md) — version-scoped resource ownership, lease-based draining, and multi-replica limitations.
- [Authorized result cache](docs/RESULT-CACHE.md) — opt-in Java read-result caching, opaque handles and security lifecycle.
