# Enterprise Customer360 federation

This sample composes CRM (C#), Finance (Java) and Support (C#) using the shared YAML contracts in `src/enterprise/federation/definitions`.
The canonical semantic model is compiled by the existing `Foundgine.Runtime.Configuration` YAML pipeline in both languages.
The federation declarations remain application-owned: domain capabilities and sample data live with each domain; identity anchors,
service ownership, the event-driven CustomerHealth projection, capture policy and the derived CustomerHealth workflow live in the
integration/workflow contracts.

## Configuration layers

- `definitions/customer360.yaml` is the Foundgine.Runtime configuration root. It includes the domain-owned model contracts and the single
  `integration/services.yaml` declaration. Both language runners call the generic Runtime compilers directly.
- `definitions/integration/enterprise.yaml` is the federation host manifest: participating domains, host languages, local endpoints and
  references to the identity contract, services, development callers and workflows.
- `definitions/integration/relationships.yaml` owns canonical identity anchors and cross-domain relationships.
- `definitions/integration/services.yaml` is the single source for service/model ownership, persistence and event declarations. It is
  included by the Runtime root and referenced by the federation host manifest; there is no separate fragment/wrapper pair.
- `definitions/integration/capture.yaml` declares the Debezium outbox capture; `sync.yaml` declares the transport, the outbox poller, the
  consumers and the CustomerHealth projection. `tools/sync_codegen.py` compiles both into `generated/` (sync plan, migrations, topics,
  connector configs).
- Domain `domain.yaml` files own vocabulary and capabilities; `model.yaml` files own model contracts; `data.yaml` files are in-memory demo rows.
- `definitions/scenarios.yaml` is the shared C#/Java conformance corpus; `workflows/customer-health.yaml` declares the derived workflow.

The Runtime root and federation host manifest serve different consumers: the former compiles one cross-domain semantic catalog so normal
relationship validation can verify targets (for example `Invoice.account -> BillingAccount`); the latter describes which independently
hosted domains participate. The original domain boundaries remain authoritative for hosting, persistence and authorization.

## Build status

The C# and Java adapters reference the current Foundgine.Runtime configuration compilers. Run the existing federation conformance
commands plus the language-specific builds from the repository's normal build environment. This checkpoint environment did not
have the .NET SDK or Maven installed, so those builds cannot be claimed as verified here.

## Temporal execution

`customer-health.yaml` remains the workflow contract and its execution plan is derived from the grounded intent. The existing
Foundgine Temporal extension is the C# workflow host; domain invocation must be registered as activities against the domain
endpoints declared in `enterprise.yaml`. No live Temporal server is implied.

## Data sync (outbox -> Kafka -> inbox -> CustomerHealth)

The declared data flow runs for real in the Python reference runtime (`src/federation/python`, see its section in
`src/federation/README.md`) against PostgreSQL and Kafka:

```sh
docker compose -f src/enterprise/federation/docker-compose.yml up -d --wait   # Postgres (4 service DBs) + Kafka
sh src/federation/python/run.sh                                                # migrate, topics, seed, relay, consume, show
sh src/federation/python/run.sh --test                                         # sync test suite
```

`--profile debezium` adds Kafka Connect with Debezium; `infra/register-connectors.sh` registers the generated outbox connectors.
Use either Debezium or the outbox poller (`run.sh relay`) per database, never both.
