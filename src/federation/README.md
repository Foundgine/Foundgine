# Federated intent orchestration (Customer 360)

The Customer360 sample composes three independently owned domains. Its application declarations live under
`src/enterprise/federation/definitions`; the C# and Java runners under `src/federation` are parity/conformance hosts.
Both runners compile `customer360.yaml` directly through the existing Foundgine Runtime configuration, semantic and integration compilers.

Three independently defined domains, one identity contract and one derived-step workflow:

| Domain | Host language | Owns |
|---|---|---|
| crm | C# (.NET 10) | Customer, segment, churn risk |
| finance | Java | BillingAccount, Invoice, balances |
| support | C# (.NET 10) | Requester, Ticket, severity |

```text
src/enterprise/federation/definitions/
├── domains/<crm|finance|support>/domain.yaml   # vocabulary (aliases) and capabilities
├── domains/<...>/model.yaml                    # models in the existing Foundgine YAML model shape
├── domains/<...>/data.yaml                     # in-memory demo rows (not fingerprinted)
├── integration/enterprise.yaml                 # federation host manifest: domains, hosts, endpoints
├── integration/relationships.yaml              # shared identity anchors + cross-domain relationships
├── integration/services.yaml                   # one canonical service/ownership declaration
├── integration/capture.yaml                    # outbox capture policy (declaration only)
├── integration/dev-callers.yaml                # DEV ONLY bearer tokens -> claims
├── workflows/customer-health.yaml              # unified intent workflow (steps derived from intent)
├── customer360.yaml                            # Foundgine.Runtime cross-domain semantic root
└── scenarios.yaml                              # shared C#/Java conformance vectors
```

Build the C# and Java runners from the repository root:

```powershell
dotnet build src/federation/csharp/Foundgine.Federation.Cli
mvn -f src/java/pom.xml -pl ../federation/java -am package
```

Run the C# and Java `FederationCli` conformance commands against `src/enterprise/federation/definitions`, then compare
both summary files. The Python differential harness additionally exercises the shared intent corpus and YAML edge cases.

`differential.py` runs both CLIs over a corpus of intents and requires byte-identical output, then checks YAML edge cases against
expected values (parity cannot catch a bug both ports share) and YAML limits (nesting depth, unknown escapes). The service ownership
and capture declarations have their own rule checks: `python3 federation/tools/platform_check.py`; `platform_diff.py` compares the
Java (and optional C#) loader diagnostics with that Python reference.

Known limits: a clause with no separator is rejected only when it splits into two strong, different capabilities
(`Planner.SPLIT_MINIMUM_SCORE`); thresholds are tuned to the three demo domains. The YAML reader is a subset reader
(max nesting 64) for trusted definitions files.

Remaining integration work:

1. Implement and host the CRM/Finance/Support domain APIs, including `/.well-known/foundgine/domain-metadata`, fingerprint
   pinning and per-domain claim revalidation. The current federation runner still uses in-memory domain adapters.
2. Wire the YAML-derived CustomerHealth workflow into the existing C# Temporal process catalog and implement its activity
   adapters. The Java side currently supplies the federated domain capability/planning implementation; the repository does not
   yet contain a Java Temporal host equivalent to `Foundgine.Extensions.Temporal`.
3. Port the sync runtime below to the C# and Java hosts (EF Core / JPA owner writes + outbox, hosted consumers) with the Python
   runtime and its tests as the reference.

## Data sync runtime (`python/`)

`foundgine_federation_sync` executes `generated/sync-plan.v1.json` (compiled from `services.yaml`, `capture.yaml` and `sync.yaml` by
`tools/sync_codegen.py`):

```text
owner write (entity + outbox row, one transaction)
  -> relay (outbox poller, or the generated Debezium outbox connector)
  -> foundgine.api.<service>.events (key = aggregate id)
  -> customer-health-api consumer: inbox (idempotency) -> source state (versioned) -> CustomerHealth row + its own outbox event
  -> Kafka offset committed after the database commit
```

| Rule | Behaviour |
|---|---|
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
docker compose -f src/enterprise/federation/docker-compose.yml up -d --wait
sh src/federation/python/run.sh                # demo over Kafka; --memory: Postgres only, in-process transport
sh src/federation/python/run.sh relay --loop   # long-running relay; `consume --loop` for the consumer (+ completeness checks)
sh src/federation/python/run.sh --test         # needs FOUNDGINE_TEST_POSTGRES (defaulted to the compose server)
FOUNDGINE_SECRET_KAFKA_BOOTSTRAP=127.0.0.1:59092 sh src/federation/python/run.sh --test   # + Kafka round trip
```

Connection strings come from `FOUNDGINE_SECRET_<ASSET>` (e.g. `FOUNDGINE_SECRET_CRM_POSTGRES`), Kafka from
`FOUNDGINE_SECRET_KAFKA_BOOTSTRAP`; `run.sh` defaults them to the compose ports (Postgres 55433, Kafka 59092, Connect 58083).
CI: `.github/workflows/federation-sync.yml`. Not yet covered: the periodic reconciliation scheduler (run `snapshot` on an interval)
and the Debezium path in CI (the profile is for local use).
