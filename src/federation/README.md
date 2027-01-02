# Federated intent orchestration (Customer 360)

This is Foundgine's main sample. For the complete, plain-language explanation read [docs/FEDERATION.md](../../docs/FEDERATION.md); this file holds the working notes for the runners and generators.

The Customer360 sample composes four independently owned domains. Its application declarations live under
`codegen/input/Customer360/definitions`; the C# and Java runners under `src/federation` are parity/conformance hosts.
`federation.yaml` is the canonical Foundgine.Runtime configuration and contains the provider-neutral
`extensions.foundgine.federation` declaration: model ownership (including the composite `customer-health` projection owner),
shared identities and anchors, cross-domain relationships, and the derived `customer-health` and `customer-collections` workflows. Both runners compile that same document through
`FoundgineYamlFederationCompiler.CompileExecutionPlan`; no sample-specific compiler defines federation ownership or workflow semantics.
The domain-local vocabulary, models, capabilities and provider data remain with each owning domain. C# and Java application catalogs
are generated from the canonical Runtime declaration plus those domain-owned files.

Four independently defined domains, one identity contract and one derived-step workflow:

| Domain | Host language | Owns |
|---|---|---|
| crm | C# (.NET 10) | Customer, segment, churn risk |
| finance | C# (.NET 10) | BillingAccount, Invoice, Payment, balances |
| commerce | C# (.NET 10) | Order, Shipment, Return |
| support | C# (.NET 10) | Requester, Ticket, severity |
| customer-health | Composite service owner | CustomerHealth projection; not an intent-query domain endpoint |

```text
codegen/input/Customer360/definitions/
├── domains/<crm|finance|commerce|support>/domain.yaml   # vocabulary (aliases) and capabilities
├── domains/<...>/model.yaml                    # models in the existing Foundgine YAML model shape
├── domains/<...>/data[.<tenant>].yaml          # in-memory demo rows per tenant (not fingerprinted)
├── integration/enterprise.yaml                 # federation host manifest: domains, hosts, endpoints
├── integration/services.yaml                   # one canonical service/ownership declaration
├── integration/capture.yaml                    # outbox capture policy (declaration only)
├── integration/dev-callers.yaml                # DEV ONLY bearer tokens -> claims
├── federation.yaml                            # canonical Runtime root + extensions.foundgine.federation
└── scenarios.yaml                              # shared C#/Java conformance vectors
```

`python codegen/generate.py` turns `scenarios.yaml` into scenario tests in `codegen/output/<name>/tests/`. Run the C# ones with `dotnet run --project codegen/output/Customer360/tests/csharp`.

Build the C# and Java runners from the repository root:

```powershell
dotnet build src/federation/csharp/Foundgine.Federation.Cli
mvn -f src/java/pom.xml -pl ../federation/java -am package
```

The C# and Java application catalogs are generated and validated automatically by the `Foundgine.Federation` MSBuild target. The normal developer path is:

```sh
dotnet build src/federation/csharp/Foundgine.Federation.Cli
```

No separate code-generation command is required. The build invokes the shared `Foundgine.Aot` Python engine, writes both generated catalogs, checks that the outputs are current, and includes the generated C# source in compilation. Python 3 and PyYAML (install with `python -m pip install -r src/federation/tools/requirements-codegen.txt`) must be installed; on Windows installations that expose only the Python launcher, pass `-p:FoundginePython=py`. CI runs the generator in `--check` mode before building so stale committed output fails rather than being silently repaired. Build and run the C# and Java `FederationCli` conformance commands against `codegen/input/Customer360/definitions`, then compare both summary files. The Python differential harness additionally exercises the shared intent corpus and YAML edge cases.

`differential.py` runs both CLIs over a corpus of intents and requires byte-identical output, then checks YAML edge cases against
expected values (parity cannot catch a bug both ports share) and YAML limits (nesting depth, unknown escapes). The service ownership
and capture declarations have their own rule checks: `python3 federation/tools/platform_check.py`; `platform_diff.py` compares the
Java (and optional C#) loader diagnostics with that Python reference.

The generated factory supports both the in-process conformance composition and externally hosted domain endpoints. The HTTP transport is implemented in both language ports. The Temporal adapter registers the compiled Runtime workflow directly; it creates only the execution-plan contract required by the Temporal starter, not a second federation workflow declaration. The conformance runners also prove that federation-wide authorization preflight denies a plan before any domain endpoint is invoked, while the independent domain-boundary check proves each domain still enforces its own authorization.

Known limits: a clause with no separator is rejected only when it splits into two strong, different capabilities
(`Planner.SPLIT_MINIMUM_SCORE`); thresholds are tuned to the three demo domains. The YAML reader is a subset reader
(max nesting 64) for trusted definitions files.

Generated language catalogs:

- C#: `../../codegen/output/<set>/catalogs/csharp/GeneratedFederationCatalog.g.cs` (compiled into `Foundgine.Federation`)
- Java: `../../codegen/output/<set>/catalogs/java/com/foundgine/federation/GeneratedFederationCatalog.java` (added as a source root of the Java module)
- Generator: `tools/generate_catalog.py`
- Run, check or clean every generator with one command from the repository root: `python codegen/generate.py` (flags and recipes in [codegen/GENERATOR-GUIDE.md](../../codegen/GENERATOR-GUIDE.md))
- One command for all generators (generate, `--check`, `--clean` to start from only the YAML): see the [generator guide](../../codegen/README.md)
- The host adapters preserve model versions on every compiled identity anchor and relationship target. Subject grounding and generated-catalog validation compare `domain/model@version`, not model names alone; this prevents a later version of a model from silently satisfying an anchor declared against an earlier version. The generated catalogs contain application metadata plus the sample composition factory. `GeneratedFederationCatalog.CreateOrchestrator` (C#) / `createOrchestrator` (Java) validates the generated contract and wires the YAML-loaded domain definitions to the generic `MemoryDomain`, `DomainEndpoint` and `Orchestrator` host abstractions. The CLI and conformance runner use this generated factory; they no longer hand-assemble the domain endpoint graph. Generic parsing, YAML validation, federation ownership/identity/workflow compilation, activation and integration binding compilation remain in Foundgine.Runtime. The C# and Java planners, validators and orchestrators consume the compiled Runtime federation plan directly; identity, relationship and workflow declarations are not remapped into host-side federation contract or workflow records. The in-memory provider and orchestration engine remain reusable host implementations, not generated application logic.
Temporal registration consumes the compiled Runtime federation plan directly:
`AddFederatedWorkflow(federation.Plan, workflowName, workflowVersion, resolver)`. The generated catalog validates
application metadata but does not manufacture another workflow declaration. The same compiled workflow object is used
by the federation planner, Temporal registration and intent-submission service; host-owned capability bindings remain
separate execution configuration.

Domain metadata and authorization boundary (C# and Java):

- Every `IDomainEndpoint` / `DomainEndpoint` publishes a typed `DomainMetadata` document containing its domain identity,
  domain version, pinned SHA-256 fingerprint, model names and capability-to-required-claims declarations.
- Discovery fails closed if the live domain identity, version or fingerprint differs from the federation's pinned YAML.
  Each execution response is also checked for the expected domain, capability and fingerprint.
- The orchestrator accepts an injectable `ICallerClaimsResolver` / `CallerClaimsResolver` for its preflight authorization.
  Each domain endpoint independently accepts its own resolver and revalidates the original bearer token at the provider boundary.
  Production hosts should use their identity provider in both places; the YAML caller table is explicitly a local-demo resolver only.
- The generated catalog factory has an overload accepting externally hosted endpoints and the trusted preflight resolver. Domain hosts
  can therefore be replaced without changing generated application declarations or the generic orchestration engine.
- Authorization failures use the shared `DomainAccessDeniedException` contract, allowing HTTP adapters to map a domain's 403 response
  into the same fail-closed orchestration outcome.
- The conformance runners include an independent-domain-authorization check: orchestrator preflight is allowed, while Finance's own
  resolver rejects the caller before data is returned.
- No caller claims are accepted from intent text, workflow payloads or model output. The bearer token is forwarded unchanged.

HTTP domain transport (C# and Java):

- `HttpDomainEndpoint` implements the remote `IDomainEndpoint` / `DomainEndpoint` contract and forwards the original bearer token unchanged.
- `DomainHttpHost` exposes the shared intent catalogue at `GET /.well-known/foundgine/domain-metadata`, the Federation planner's pinned transport metadata at `GET /.well-known/foundgine/federation-domain-metadata`, and `POST /capabilities/{capability}/execute` using ASP.NET Core (C#) and the JDK `HttpServer` (Java). The two metadata contracts are deliberately separate: Temporal discovery consumes the shared intent catalogue; the Federation transport verifies its own version/fingerprint contract.
- Each host resolves the caller independently. A domain denial is returned as HTTP 403 and translated by both clients into the shared `DomainAccessDeniedException` contract.
- `ask-http` executes the generated workflow through the configured remote endpoints. `serve` starts one domain host.
- The local sample hosts use `integration/dev-callers.yaml` only. Production deployments must inject an IdP-backed claims resolver, use HTTPS, and never log bearer tokens.

Local HTTP demonstration (from the repository root, in three terminals):

```sh
# CRM C# host
dotnet run --project src/federation/csharp/Foundgine.Federation.Cli -- serve codegen/input/Customer360/definitions --domain crm
# Finance Java host (after Maven package; use the federation/workflow module classpath)
java -cp <federation-and-workflow-classpath> com.foundgine.federation.FederationCli serve codegen/input/Customer360/definitions --domain finance
# Support C# host
dotnet run --project src/federation/csharp/Foundgine.Federation.Cli -- serve codegen/input/Customer360/definitions --domain support
```

Then run the same generated workflow against the remote hosts:

```sh
dotnet run --project src/federation/csharp/Foundgine.Federation.Cli -- ask-http codegen/input/Customer360/definitions --caller analyst "Show me customers with overdue invoices and open support tickets."
# Java equivalent: FederationCli ask-http <definitions> --caller analyst <intent>
```

The endpoint URLs are application deployment configuration in `integration/enterprise.yaml`: CRM `4801`, Finance `4802`, Support `4803`. They are not embedded in Foundgine.Runtime.

Temporal integration progress:

- `Foundgine.Extensions.Temporal` can register a compiled Runtime federation workflow with host-owned operation bindings and start it from a validated, metadata-grounded `WorkflowIntentComposer.Plan` (`AddFederatedWorkflow` / `StartFederatedAsync`). The caller never supplies Temporal operation names.
- The generic Temporal workflow validates each capability result against the grounded domain/capability/fingerprint and YAML identity anchor, then applies the declared identity join and projects YAML output fields into the configured output entity. A grounded subworkflow may now return multiple capability envelopes, allowing one semantic subworkflow to expose multiple output measures without hardcoding those measures in Temporal.
- The generated C# catalog bridges the canonical `federation.yaml` Runtime federation declaration into a `FoundgineYamlFederatedWorkflow` declaration.
- `Foundgine.Federation.Temporal` now provides the sample-side generic capability activity, a resolver constrained by the generated capability catalogue, and a submission service that discovers live domain fingerprints, plans from the Federation YAML, preflights caller claims, maps the plan into the shared Temporal contract and starts the workflow. It uses a short-lived domain-scoped credential provider at execution time; user bearer tokens are not placed in Temporal history.
- Both C# and Java domain hosts now publish the shared intent metadata contract at `/.well-known/foundgine/domain-metadata` separately from the Federation transport metadata at `/.well-known/foundgine/federation-domain-metadata`.
- The Java sample remains a domain host; the repository does not yet contain a Java Temporal host equivalent to `Foundgine.Extensions.Temporal`.

### Running it over Temporal

`csharp/Foundgine.Federation.Host` runs as two processes from one build: `api` (accepts intents, serves results) and
`worker` (executes the capability activities). The end-to-end script starts Temporal, the CRM (C#), Finance (Java) and
Support (C#) domain hosts, the worker and the API, then checks the joined result and the authorization refusals. It needs
Docker, .NET 10, a JDK and Maven, and Python 3 with PyYAML.

```sh
sh src/federation/e2e-temporal.sh
```

CI: `.github/workflows/federation-temporal.yml`.

| Route | Behaviour |
|---|---|
| `POST /federation/intents` | plans the intent, checks the caller's claims, starts the workflow |
| `GET /federation/workflows/{id}` | status, then the `CustomerHealth` rows; only the caller's tenant, and only with every claim the executed steps require |

Outside development the host requires `Authentication:Authority` and `Authentication:Audience` (JWT bearer; claims are
read from `scope`, `scp` or `roles`, tenant from `tenant_id`), and the worker requires `Federation:ClientCredentials`
(`TokenEndpoint`, `ClientId`, `ClientSecret`, `Scopes` per domain). Static development tokens are used only when the
environment is `Development` **and** `Federation:UseDevelopmentIdentities` is `true`.

### Domain hosts behind an identity provider

`serve` on both the C# (`federation.dll`) and Java (`FederationCli`) domain hosts validates RS256 JWTs when given
`--jwt-issuer`, `--jwt-audience` and `--jwks-uri` (or `FEDERATION_JWT_ISSUER`, `FEDERATION_JWT_AUDIENCE`,
`FEDERATION_JWKS_URI`); all three are required together. Without them the host prints a warning and accepts only the
static tokens in `dev-callers.yaml`.

`JwtCallerClaimsResolver` (C#: `Foundgine.Federation`, Java: `com.foundgine.federation`; BCL/JDK only, no packages) checks the
signature against the IdP's JWKS, then issuer, audience, `exp` and `nbf` (one minute of clock skew), and returns the
claims from `scope`, `scp` and `roles`. Only `RS256` is accepted. An unknown `kid` triggers a JWKS refetch, at most once
every 30 seconds, so key rotation works; an unreachable JWKS fails closed. Any failure yields an empty claim set, which
the domain refuses with `403`.

Tenant partitioning: a domain serves a caller only the rows of the tenant in the caller's verified credential (JWT claim
`tenant_id`, configurable; `tenant:` in `dev-callers.yaml`). `data.yaml` holds tenant `dev-tenant`; `data.<tenant>.yaml` adds another
tenant. A caller with no tenant is denied, and a tenant without data sees no rows. The tenant never comes from the request body.
The Python sync runtime seeds the same files (`seed --tenant T` limits it to some tenants).

Tests: `dotnet run --project src/federation/csharp/Foundgine.Federation.JwtChecks` and
`JwtCallerClaimsResolverTest` (Java, including a live domain host that accepts an IdP token and refuses a development token).

Remaining integration work:

1. Verify the worker's client-credentials grant against a real identity provider. The domain hosts can now validate IdP
   tokens (see "Domain hosts behind an identity provider"), but the end-to-end script still runs on development tokens.
2. Port the sync runtime below to the C# and Java hosts (EF Core / JPA owner writes + outbox, hosted consumers) with the Python runtime and its tests as the reference.

## Customer registers and coverage

CRM supplies the customer list. Finance, Support and Commerce each keep a register of the customers they know, and each
reports how many it recognised out of those it was asked about (`asked`, `recognised`, `unrecognised`). An unrecognised
customer is unknown to that domain: never read it as "without" or zero. `recognised` is null for a domain with no
register. A host for a domain that has a register must report recognition, or the request fails.

### Upgrading an existing installation

- Fill `commerce.accounts` (one row per tenant and `customer_number`, with `display_name`) before serving requests, or
  Commerce treats every customer as unknown. Load it from your customer master, not from `commerce`'s orders: a customer
  with no orders must be in the register too.
- The `customer-health-api` migrations are now `V2__unknown_counts` and `V3__repair_requests`. Recreate any test database
  that ran the earlier `V3` and `V4`.

## Data sync runtime (`python/`)

`foundgine_federation_sync` executes `codegen/output/<set>/sync/sync-plan.v1.json` (compiled from `services.yaml`, `capture.yaml` and `sync.yaml` by
`tools/sync_codegen.py`):

```text
owner write (entity + outbox row, one transaction)
  -> relay (outbox poller, or the generated Debezium outbox connector)
  -> foundgine.api.<service>.events (key = `<tenant>:<aggregate id>`)
  -> customer-health-api consumer: inbox (idempotency) -> source state (versioned) -> CustomerHealth row + its own outbox event
  -> Kafka offset committed after the database commit
```

| Rule | Behaviour |
|---|---|
| Tenancy | every row, event and projection record belongs to one tenant (`tenant_id`, first column of every key, index and foreign key; envelope field `tenant`, envelope `schemaVersion` 2). Source state, pending waits, joins, counts and deletes are per tenant; an event without a valid tenant is malformed and dead-lettered. Owner writes name their tenant explicitly (no default) |
| Duplicates | inbox primary key on the event id: redelivery is a no-op (`duplicate`) |
| Ordering | per aggregate: version not above the stored one is `stale`; a snapshot at the same version is `unchanged` |
| Origin | only the model's owner on its own topic is accepted (`rejected` otherwise); own events are `own-origin` |
| Required parts | first insert waits for Customer + BillingAccount (`customer_health_pending`); existing rows update immediately |
| Completeness | after `completeness.timeout` a waiting composite is written with `sync_status = incomplete` |
| Deletion | deleting a required part deletes the composite and emits `CustomerHealth.deleted` |
| Aggregates | `OpenTickets` counts Ticket rows with Status `open`/`pending` |
| Failures | malformed messages go to `<topic>.dlq` at once; processing errors after `maxAttempts` (inbox outcome `dead-lettered`) |
| Recovery | `snapshot` (initial load/reconciliation), `rebuild` (from source state), `rebuild --replay` (clear and re-consume) |

```sh
pip install -r src/federation/python/requirements.txt
docker compose -f src/federation/docker-compose.yml up -d --wait
sh src/federation/python/run.sh                # demo over Kafka; --memory: Postgres only, in-process transport
sh src/federation/python/run.sh relay --loop   # long-running relay; `consume --loop` for the consumer (+ completeness checks)
sh src/federation/python/run.sh --test         # needs FOUNDGINE_TEST_POSTGRES (defaulted to the compose server)
FOUNDGINE_SECRET_KAFKA_BOOTSTRAP=127.0.0.1:59092 sh src/federation/python/run.sh --test   # + Kafka round trip
```

Schema change: tenancy was added by regenerating `V1__*.sql` (not a V2 migration), so a database created from the earlier V1
fails the checksum check and must be recreated. Event `schemaVersion` 1 (no tenant) is refused.

Connection strings come from `FOUNDGINE_SECRET_<ASSET>` (e.g. `FOUNDGINE_SECRET_CRM_POSTGRES`), Kafka from
`FOUNDGINE_SECRET_KAFKA_BOOTSTRAP`; `run.sh` defaults them to the compose ports (Postgres 55433, Kafka 59092, Connect 58083).
CI: `.github/workflows/federation-sync.yml`. Not yet covered: the periodic reconciliation scheduler (run `snapshot` on an interval)
and the Debezium path in CI (the profile is for local use).

### Temporal capability execution adapter

`csharp/Foundgine.Federation.Temporal` is the sample/application integration layer between the YAML-generated federation catalog and the generic Temporal extension. It provides one generic `FederatedDomainCapabilityOperation` for every grounded domain capability; the host-owned binding resolver validates the `(domain, capability, version)` tuple against the generated capability catalog and maps it to that one operation. It does not add CRM, Finance or Support rules to Foundgine.Runtime or Foundgine.Extensions.Temporal.

The worker host supplies trusted `IDomainEndpoint` instances and an `IFederationDomainCredentialProvider`. The credential provider must mint a short-lived domain-scoped service credential for the workflow tenant and initiator; the workflow payload never supplies a bearer token or endpoint URL. The activity reads the workflow's ISO `asOf` date, derives any identity filter from declared dependency outputs and the compiled YAML identity anchors, calls the owning domain, verifies the returned domain/capability/fingerprint, and emits the standard Temporal stitching envelope.

For this sample the start payload is `{"asOf":"YYYY-MM-DD"}`. The API host can call `AddFederatedIntentSubmission(federation, endpoints, callerClaimsResolver)`; this registers the compiled Runtime workflow, its resolver and all configured metadata endpoints, and exposes `FederatedIntentSubmissionService` through DI. The worker calls `AddFederatedDomainCapabilityExecution(federation, endpoints)` and registers its `IFederationDomainCredentialProvider` plus the Temporal worker's `IFoundgineTemporalSecurityContextFactory`. The API then resolves `FederatedIntentSubmissionService` and calls `SubmitAsync` with its authenticated tenant, initiator, business key, intent, JSON payload and caller bearer token. The development caller resolver is only for the local sample; production hosts must inject an IdP-backed resolver and domain credential provider. This adapter is intentionally read-only; it does not advertise compensation for domain queries.

The same integration assembly also provides `FederatedIntentSubmissionService`. The API host loads the federation definition from YAML, supplies its trusted `IDomainEndpoint` registrations and caller-claims resolver, and calls `SubmitAsync` with the authenticated tenant/initiator, caller bearer token and business payload. The service discovers each domain's live version/fingerprint, runs `FederatedPlanner` against the YAML workflow, preflights the caller's required claims, maps the resulting direct capability steps into the shared `WorkflowIntentComposer.Plan` contract, and calls `StartFederatedAsync`. An unsupported or ambiguous intent, unavailable/stale domain, or denied caller does not start Temporal. This keeps intent planning and authorization at the authenticated host boundary; an external caller cannot submit operation names, endpoint URLs, or a pre-grounded plan.

The HTTP adapter `MapFederatedIntentSubmission()` exposes `POST /federation/intents` for that service. The request body contains only `businessKey`, `intent` and a JSON `payload`; tenant and initiator are read from the authenticated principal (configurable claim types), and the original bearer token is passed to the trusted caller-claims resolver. The route requires authorization and returns `202` with `{ workflowId, alreadyExisted }` and a `Location` header only after Temporal accepts the grounded plan (`200` if the workflow already existed), `403` for authorization denial, and `422` with `{ error }` when the intent cannot be grounded. The response shape and the 64 KiB intent and payload limits match `MapFoundgineWorkflowIntents`; the plan is not returned. Example API wiring:

```csharp
var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();
app.MapFederatedIntentSubmission(tenantClaimType: "tenant_id", initiatorClaimType: "sub");
app.Run();
```

Example request (no caller identity, tenant, endpoint or Temporal operation names):

```json
{
  "businessKey": "customer-10042",
  "intent": "Show customers with overdue invoices and open support tickets.",
  "payload": { "asOf": "2026-12-11" }
}
```


## One entry, several workflows (`entries`)

`extensions.foundgine.federation.entries` declares a public entry that exposes only the capabilities of the workflows it routes to:

```yaml
entries:
  - name: customer-360
    routes: [customer-health, customer-collections]
```

Callers (CLI, `POST /federation/intents`) address the entry and never name a workflow. The router plans the intent against every route; the routes that can process it are the candidates, and the winner is chosen in this order:

1. **Availability**: the workflow processing the fewest tasks right now (an unreadable load counts as unknown and never wins on load alone).
2. **Depth**: the shallowest plan, i.e. the shortest chain of dependent steps between the subject and the domains.
3. **Registration order**: the route listed first.

The load is read from `GET /federation/load` (the caller's tenant: running executions per workflow) on the Temporal host, and from the orchestrator's in-flight counter for in-process hosts. The generator validates that every route exists, is listed once, shares one subject identity and that an entry never shares a workflow's name.

## Reconciled reads and repair (CustomerHealth)

An event can be delayed or lost, so the stored projection can be old without looking old. `query --tenant T --key K`
asks each owner for its current rows and `row_version`, builds the answer from those rows (not the stored copy), and adds a
`reconciliation` column:

| status | meaning |
|---|---|
| `current` | the stored copy was built from the same versions |
| `refreshed` | the versions differed; the answer is the owners' latest state and a re-publish was requested |
| `unverified` | a domain could not be reached; its values are `null`, never the old ones |

`repair` separately asks owners to publish subjects the projection has no rows for, with backoff (`repair` in `sync.yaml`).

Limits: every reconciled read calls every owner. The default owner calls use the owners' databases; in production implement
`ask` (Python) or `Owners` (Java, C#) over each owner's API. Plain reads of the projection table (`show`) are not reconciled.
A lost delete event is detected on each read but a re-publish cannot remove the stored row.

A workflow in `federation.yaml` declares how fresh a read of the stored composite must be, with an optional override per domain:
`consistency: { default: cached, domains: { finance: verified } }`. Absent means `verified`. `read` (or
`query --workflow`) applies it; a caller can require `verified` but cannot loosen it. It applies to reads of the stored
projection, not to the live workflow run, which already calls the domains.
