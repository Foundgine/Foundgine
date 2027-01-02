# Federation: the Customer 360 sample

Customer 360 is Foundgine's **main sample**. It shows the whole platform working on one realistic problem: a business whose customer data is spread over four independently owned services, and whose people (and AI agents) want to ask one question across all of them.

> "Show me customers at risk of churn who have overdue invoices and open support issues."

No single service can answer that. CRM knows who is at risk, Finance knows who owes money, Support knows who has open tickets. Federation is how Foundgine answers it without copying anyone's tables, without a shared database, and without letting any service see data its caller is not allowed to see.

Everything described here lives in [`src/federation`](../src/federation) and is declared in YAML under [`codegen/input/Customer360/definitions`](../codegen/input/Customer360/definitions).

## The cast

| Service | Language | Owns | Database |
|---|---|---|---|
| `crm-api` | C# (.NET 10) | `Customer`: number, name, segment, churn risk | its own PostgreSQL database |
| `finance-api` | Java | `BillingAccount`, `Invoice`: balances, due dates, status | its own PostgreSQL database |
| `commerce-api` | C# (.NET 10) | `CommerceAccount` (the register), `Order`, `Shipment`, `Return` | its own PostgreSQL database |
| `support-api` | C# (.NET 10) | `Requester`, `Ticket`: severity, status | its own PostgreSQL database |
| `customer-health-api` | composite owner | `CustomerHealth`: one row per customer, built from its owners' events | its own PostgreSQL database |

Mixed languages are deliberate: the YAML contract, the conformance vectors and the generated catalogs are shared, so a C# service and a Java service behave the same way.

Finance, Support and Commerce keep customer registers, and a result says how many of the customers asked about each one
recognised. An unrecognised customer is unknown, not "without" or zero. See
[the runner notes](../src/federation/README.md#customer-registers-and-coverage), which also cover upgrading.

## What you declare

Everything is YAML. Each file has one job.

| File | What it declares |
|---|---|
| `domains/<name>/model.yaml` | The models the domain owns: properties, aliases ("customer, client, account"), operations. |
| `domains/<name>/domain.yaml` | The capabilities people can ask for (`FindAtRiskCustomers`), their weighted aliases ("likely to churn", weight 0.9), the claims required to use them, and the filters they apply. |
| `domains/<name>/integration.yaml` | Where the model is stored: schema, table, key, columns, indexes. The generated database schema comes from this. |
| `integration/services.yaml` | The services: who owns which models, which database asset each uses, event topics, subscriptions and the composite's parts. |
| `integration/capture.yaml` | Which outbox table Debezium reads for each service. |
| `integration/sync.yaml` | The Kafka transport, relay mode, consumer retry policy and how the composite's aggregates are computed. |
| `integration/enterprise.yaml` | The host manifest: which domain runs where. |
| `federation.yaml` | The root: it includes the files above, declares shared identities, cross-domain relationships and the `customer-health` workflow. |
| `scenarios.yaml` | Shared conformance vectors that the C# and Java runners must both satisfy identically. |

Credentials never appear in these files. A database or Kafka cluster is named by reference (for example `secrets/crm-postgres`) and the host resolves it from its own secret store.

## Idea 1: one shared identity, many owners

The same real-world customer is a `Customer` in CRM, a `BillingAccount` in Finance and a `Requester` in Support, each with a different key. The federation declares one canonical identity with an anchor in each domain:

```yaml
identities:
  - name: Customer
    canonical: enterprise.Customer
    owner: crm
    anchors:
      - { domain: crm,     model: Customer,       version: v1, property: CustomerNumber }
      - { domain: finance, model: BillingAccount, version: v1, property: CustomerNumber }
      - { domain: support, model: Requester,      version: v1, property: AccountNumber }
```

Relationships such as `customerInvoices` and `customerTickets` start at that identity and point at a model in another domain with a declared cardinality. Anchors carry model versions, so a later version of a model cannot silently satisfy an anchor written against an earlier one.

## Idea 2: each domain owns its own vocabulary

CRM says "at risk of churn", Finance says "overdue", Support says "unresolved cases". Each domain publishes its own aliases and Foundgine grounds the words of a request against all of them, so the caller does not need to know which service owns what:

| Request | Result |
|---|---|
| "Show me customers at risk of churn." | `COMPLETED`, CRM only |
| "...at risk of churn who have overdue invoices and open support issues." | `COMPLETED`, CRM + Finance + Support, intersected |
| "Show me clients who owe money and have unresolved cases." | `COMPLETED`: different words, same capabilities |
| "Show me accounts with problems." | `NEEDS_CLARIFICATION`: "problems" matches a capability in every domain, so the options are listed rather than guessed |
| "Show me suppliers with late shipments." | `UNSUPPORTED`: nothing in the federation knows suppliers |
| "...overdue invoices or open tickets." | `COMPLETED`: customers matching either condition (durable Temporal submission answers `UNSUPPORTED`) |
| "...without payments or orders." / "...with invoices but no payments." | `COMPLETED`: excluded conditions remove every customer they match (durable Temporal submission answers `UNSUPPORTED`) |
| "...without invoices and tickets." / "...with invoices without payments." | `NEEDS_CLARIFICATION`: the negation has two readings |
| "...overdue invoices and open tickets or payments." | `NEEDS_CLARIFICATION`: mixing `and` with `or` has two readings |

Ambiguity is returned to the caller, never resolved by a guess. The exact vectors are in `scenarios.yaml` and run identically in C# and Java.

## Idea 3: two ways to stitch, and you can use both

**Stitch at question time (a workflow).** The `customer-health` workflow declares the question, the domains involved and which output field comes from which capability:

```yaml
execution: { mode: derived, combine: intersect, maxSteps: 8 }
output:
  entity: CustomerHealth
  fields:
    - { name: ChurnRisk,       from: crm.FindAtRiskCustomers.ChurnRisk }
    - { name: OverdueBalance,  from: finance.FindOverdueInvoices.OverdueBalance }
    - { name: OpenTicketCount, from: support.FindOpenTickets.OpenTicketCount }
```

`execution.combine: intersect` is how a workflow joins conditions linked by "and". A request whose conditions are all linked by "or" is combined as a union by the orchestrator, without changing the definition. Durable Temporal execution combines by the definition's setting, so it refuses "or" requests. Do not set `combine: union` to enable "or": durable execution would then also union "and" requests.

The orchestrator plans the steps, calls each domain through its own endpoint (in process, or over HTTP, in either language), joins the results by the shared identity and returns one answer with evidence of what each domain contributed. The workflow runs on Temporal; the Temporal adapter registers the compiled workflow directly and does not create a second declaration of it.

**Stitch ahead of time (a composite model).** `CustomerHealth` is a model of type `composite`, owned by `customer-health-api`. It is a locally stored projection built from the parts other services own, kept current by events:

```yaml
composition:
  model: CustomerHealth@v1
  completeness: { timeout: 10m, onTimeout: mark-incomplete }
  parts:
  - { model: Customer@v1,       joinProperty: CustomerNumber }
  - { model: BillingAccount@v1, joinProperty: CustomerNumber }
  - { model: Requester@v1,      joinProperty: AccountNumber, required: false }
```

Rules the platform enforces:

- A part can join by a direct key (`joinProperty`) or "smartly" through another part's reference property (`via`).
- The **first insert** waits until every required part has arrived (`Customer`, `BillingAccount`); `Requester` is optional. If the parts do not all arrive within 10 minutes the row is marked incomplete rather than guessed.
- Once the composite row exists, later events **update it immediately**.
- `OpenTickets` is an aggregate: a count of `Ticket` events whose status is `open` or `pending`, because there are many tickets per customer.
- Nothing is copied by hand. A service never reads another service's tables.

## Idea 4: no dual writes, events through an outbox

A service that changes its own data and publishes an event must not do the two separately, or it can do one and fail the other. Each owner writes the entity row and an outbox row **in the same database transaction**. Then:

```text
owner service ──(one transaction)──▶ entity table + outbox table
                                          │
              Debezium reads the outbox (production)
              or the outbox poller does (development and tests)   never both on one database
                                          ▼
                       Kafka topic  foundgine.api.<service>.events
                       key = <tenant>:<aggregate id>   (one aggregate stays ordered on one partition)
                                          ▼
              customer-health-api consumer ──▶ inbox table (deduplicated by event id)
                                          ▼
                       composition rules ──▶ CustomerHealth row
```

- The **inbox** records each received event by its id before anything is written to the composite, so redelivery is harmless.
- Consumers retry up to 5 times, then dead-letter to a `.dlq` topic.
- Deletions propagate, and a reconciliation pass (every 15 minutes) repairs drift.
- The Kafka key includes the tenant, so tenants stay isolated and per-aggregate order is preserved.

## Idea 5: security is never delegated to the workflow

- **Preflight.** The federation checks the caller's claims against every capability the plan needs **before any domain is called**. A caller who lacks `finance.read` is `DENIED` for a plan that needs Finance, but can still run a plan that does not (`restricted-domain-not-needed`).
- **Each domain enforces its own rules, again.** Every domain endpoint independently revalidates the original bearer token at its own boundary. Even if the federation were bypassed, Finance would still refuse an unauthorized caller.
- **Claims come from the host, never from the request.** They are not accepted from intent text, workflow payloads or model output. The bearer token is forwarded unchanged. The YAML caller table (`dev-callers.yaml`) is development only; production hosts use their identity provider (for example Keycloak).
- **Tenant isolation.** Each domain serves the caller's tenant only; scenarios run the same intent as two tenants and require different data.
- **Pinned contracts.** Discovery fails closed if a live domain's identity, version or SHA-256 fingerprint differs from the federation's pinned YAML, and every response is checked against the expected domain, capability and fingerprint.

## What gets generated

| Output | From | Location |
|---|---|---|
| PostgreSQL schema and migrations per service, including each outbox (and the composite's inbox) | `integration.yaml`, `services.yaml` | `codegen/output/<set>/sync/db/<service>/V1__*_schema.sql` |
| Debezium connector configs, one per outbox | `capture.yaml` | `codegen/output/<set>/sync/debezium/` |
| The sync plan | `services.yaml`, `sync.yaml` | `codegen/output/<set>/sync/sync-plan.v1.json` |
| C# and Java application catalogs and the orchestrator factory | all domain files | `codegen/output/<set>/catalogs/csharp/GeneratedFederationCatalog.g.cs`, `codegen/output/<set>/catalogs/java/.../GeneratedFederationCatalog.java` |
| Stitching model, vocabulary, workflows, schemas | the compiled contract | `codegen/output/<set>/sync/platform/` |

The generators run during the build and in `--check` mode in CI, so stale generated output fails the build instead of being silently repaired.

## Run it

Build and run the conformance hosts (no infrastructure needed):

```sh
dotnet build src/federation/csharp/Foundgine.Federation.Cli
mvn -f src/java/pom.xml -pl ../federation/java -am package
```

Check the ownership, capture and sync rules, then prove C# and Java agree byte for byte on a corpus of intents (the shared scenarios plus line breaks, casing, unicode and merged clauses):

```sh
python3 src/federation/tools/platform_check.py
python3 src/federation/tools/differential.py --definitions codegen/input/Customer360/definitions \
    --java-classes src/federation/java/target/classes \
    --csharp-dll src/federation/csharp/Foundgine.Federation.Cli/bin/Release/net10.0/federation.dll
```

Generate, check or clear the generated code with one command from the repository root (the full command reference is the [generator guide](https://github.com/Foundgine/Foundgine/blob/main/codegen/GENERATOR-GUIDE.md)):

```sh
pip install -r codegen/requirements.txt          # PyYAML only
python codegen/generate.py                       # validate the YAML, regenerate everything into codegen/output/
python codegen/generate.py --check               # verify only; exit 1 if anything is stale (what CI runs)
python codegen/generate.py --clean --dry-run     # preview a clean start: lists every generated file it would delete
python codegen/generate.py --clean               # delete all generated code and keep the YAML (asks first; add --yes to skip)
```

`codegen/output/` (next to the generator, not inside `src/`) holds everything generated. `--clean` never touches the YAML under `codegen/input/Customer360/definitions`, so you can start your own project from the declarations and run `python codegen/generate.py` again whenever you want fresh code.

Run the sync with real infrastructure (PostgreSQL and Kafka in Docker):

```sh
docker compose -f src/federation/docker-compose.yml up -d --wait
sh src/federation/python/run.sh        # migrate, create topics, seed, relay, consume, print CustomerHealth rows
# optional, production-style relay:
docker compose -f src/federation/docker-compose.yml --profile debezium up -d --wait
sh src/federation/infra/register-connectors.sh
```

Run the whole federation over Temporal, with CRM (C#), Finance (Java) and Support (C#) as separate processes:

```sh
sh src/federation/e2e-temporal.sh      # needs Docker, .NET 10, a JDK and Maven, Python 3 with PyYAML
```

## Federated mutations (preview)

One business intent can write models of several domains. `integration/mutations.yaml` declares them (Customer360 has
`OnboardCustomer`), and the stitching service hosts the endpoint and its Temporal worker:

```sh
# Java: from codegen/output/Customer360/java, with PostgreSQL, Temporal and the three owner APIs running
mvn -pl services/customer-health-api -am package exec:java -Dexec.args="mutations --port 4819"

# C#: from codegen/output/Customer360/csharp, same prerequisites
dotnet run --project services/customer-health-api -- mutations --port 4819
```

Both runtimes execute the same compiled `sync/mutation-plan.v1.json`. Java and C# can host the stitching service interchangeably; the owners behind it can be in either language.

- `POST /api/mutations` takes `mutationId`, `mutation` or `intent`, and `input`; `GET /api/mutations/{id}` reports the result.
- `intent` may also be an open intent, an object the caller composes without naming a mutation:
  `{"operations":[{"kind":"create","entity":"Customer","as":"c","fields":{...}},{"kind":"create","entity":"BillingAccount","fields":{"Id":"BA-1","Currency":"NZD","CustomerNumber":{"from":"c.CustomerNumber"}}}]}`.
  Only models in `open.models` can be written, only with `create`, in the order given, with the same claims and compensation.
  The links a declared mutation enforces through `bind` are the caller's choice here; only database foreign keys are checked.
- `FOUNDGINE_OPERATOR_TOKEN` is the credential the worker uses with the owners. It carries one tenant, so one host writes for
  one tenant; a submitter from another tenant is refused by the owners and nothing is written.
- Steps run in order. When one fails, it and the earlier ones are compensated, newest first. There is no isolation: readers
  can see a step before it is undone.
- A status of `COMPENSATION_FAILED` names the steps that need repair by hand.
- A workflow terminated by an operator keeps reporting `RUNNING`.

C# status: the planner, saga and HTTP layers are tested against fake owner services. The Temporal layer (`MutationWorkflow`, `MutationActivities`, `MutationRunner`, `MutationHost`) has not yet been compiled against the Temporalio package or run against a Temporal server, so treat the C# `mutations` command as untried end to end until `OnboardCustomer` has run through it.

## What is implemented, and what is not

Implemented and covered by shared tests: the YAML contract and platform rules in Python, C# and Java (ownership, one database per service, composition shape, capture and sync rules); the generated catalogs; vocabulary grounding, planning and the scenario outcomes above; federation preflight plus per-domain authorization; the HTTP domain transport in both languages; Temporal registration of the compiled workflow; generated schemas, Debezium configs and the sync plan; and the runnable reference sync runtime.

Still in progress, tracked in [`IMPLEMENTATION-PLAN-enterprise-platform.md`](../IMPLEMENTATION-PLAN-enterprise-platform.md): the Java hosted worker, JDBC and Kafka adapters and CLI for the sync runtime; generating complete EF Core or JPA entities and a ready-to-run API host from YAML alone; and a few planner limits (the clause splitter's thresholds are tuned to these three domains, and the YAML reader is a subset reader for trusted definitions).

## Where to read next

- [YAML-first configuration](architecture/yaml-configuration-v1.md) and [the platform extension](architecture/yaml-configuration-platform.md)
- [`src/federation/README.md`](../src/federation/README.md): the working notes for the runners and generators
- [Architecture](ARCHITECTURE.md): the execution pipeline every federated request still goes through
- [Security](SECURITY.md) and [Authorization](AUTHORIZATION.md)
