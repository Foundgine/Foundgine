# Enterprise Customer360 federation

This sample composes CRM (C#), Finance (Java) and Support (C#) using the shared YAML contracts in `codegen/input/Customer360/definitions`.
The canonical semantic model is compiled by the existing `Foundgine.Runtime.Configuration` YAML pipeline in both languages.
The federation declarations remain application-owned: domain capabilities and sample data live with each domain; identity anchors,
model ownership and the derived CustomerHealth workflow are declared in `federation.yaml` under
`extensions.foundgine.federation`. Service ownership, persistence and event declarations live in `integration/services.yaml`;
capture policy and sync behavior remain in their dedicated integration files.

## Configuration layers

- `definitions/federation.yaml` is the Foundgine.Runtime configuration root. It includes the domain-owned model contracts and the single
  `integration/services.yaml` declaration. Both language runners call the generic Runtime compilers directly.
- `definitions/integration/enterprise.yaml` is the federation host manifest: domain hosts, local endpoints, service/capture/sync references
  and development callers. It does not define federation semantics.
- `definitions/integration/services.yaml` is the single source for service/model ownership, persistence and event declarations. It is
  included by the Runtime root and referenced by the federation host manifest; there is no separate fragment/wrapper pair.
- `definitions/integration/capture.yaml` declares the Debezium outbox capture; `sync.yaml` declares the transport, the outbox poller, the
  consumers and the CustomerHealth projection. `tools/sync_codegen.py` compiles both into `codegen/output/<set>/sync/` (sync plan, migrations, topics,
  connector configs).
- Domain `domain.yaml` files own vocabulary and capabilities; `model.yaml` files own model contracts; `data.yaml` files are in-memory demo rows for tenant `dev-tenant`, and `data.<tenant>.yaml` adds another tenant's rows.
- `definitions/scenarios.yaml` is the shared C#/Java conformance corpus. The derived workflow is declared in `federation.yaml`.

The Runtime root compiles the provider-neutral federation plan, including the ownership of all six included models (the three query domains
plus the CustomerHealth projection owner), identity anchors, cross-domain relationships and the derived workflow. The enterprise host manifest
supplies deployment bindings for the three independently hosted query domains. The original domain boundaries remain authoritative for hosting,
persistence and authorization. C# and Java sample loaders obtain their typed identity/workflow views from the compiled Runtime plan; they do not
parse a second federation contract.

## Build status

The C# and Java adapters reference the current Foundgine.Runtime configuration compilers. Run the existing federation conformance
commands plus the language-specific builds from the repository's normal build environment. This checkpoint environment did not
have the .NET SDK or Maven installed, so those builds cannot be claimed as verified here.

## Temporal execution

The `customer-health` workflow contract is declared in `federation.yaml` and its execution plan is derived from the grounded intent. The existing
Foundgine Temporal extension is the C# workflow host; domain invocation must be registered as activities against the domain
endpoints declared in `enterprise.yaml`. No live Temporal server is implied.

## Data sync (outbox -> Kafka -> inbox -> CustomerHealth)

The declared data flow runs for real in the Python reference runtime (`src/federation/python`, see its section in
`src/federation/README.md`) against PostgreSQL and Kafka:

```sh
docker compose -f src/federation/docker-compose.yml up -d --wait   # Postgres (4 service DBs) + Kafka
sh src/federation/python/run.sh                                                # migrate, topics, seed, relay, consume, show
sh src/federation/python/run.sh --test                                         # sync test suite
```

`--profile debezium` adds Kafka Connect with Debezium; `infra/register-connectors.sh` registers the generated outbox connectors.
Use either Debezium or the outbox poller (`run.sh relay`) per database, never both.

The C# Federation Temporal extension consumes the compiled Runtime federation workflow directly to map grounded intent plans and stitch capability
results by the domain-owned identity anchors; application hosts provide only their capability-to-activity bindings.
