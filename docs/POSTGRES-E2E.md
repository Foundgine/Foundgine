# PostgreSQL 17 E2E

The repository has a real PostgreSQL 17 integration path.

The normal test suite does not require a database. The E2E project's `PostgreSqlFact` / `PostgreSqlTheory` attributes require `FOUNDGINE_POSTGRES_CONNECTION_STRING`. The separate authority-test project's `PostgresFact` attribute accepts either `FOUNDGINE_POSTGRES_CONNECTION` or `FOUNDGINE_POSTGRES_CONNECTION_STRING`.

**CI coverage:** the `csharp-build.yml` `integration-tests` job starts PostgreSQL 17 and exports both `FOUNDGINE_POSTGRES_CONNECTION_STRING` and `FOUNDGINE_POSTGRES_CONNECTION` for the E2E and EventStore steps, so tests guarded by `PostgreSqlFact` / `PostgreSqlTheory` run there instead of skipping. The `security-penetration` job runs the whole `Foundgine.Security.Authority.Tests` project against its own PostgreSQL with both variables set. No C# recovery-ownership test runs against PostgreSQL yet (the Java ones do, in `java-recovery-postgres`). A green job still does not prove a given test ran: check the trx or console output for skipped tests.

## PostgreSQL retrieval in the canonical lifecycle

PostgreSQL retrieval is a branch inside the canonical semantic lifecycle, not a second pipeline:

![PlantUML diagram: POSTGRES-E2E, diagram 1](assets/postgres-e2e-plantuml-01.svg)

No retrieval strategy grants authority or bypasses semantic authorization.

## Start PostgreSQL

```bash
docker compose -f docker-compose.postgres.yml up -d
```

Check:

```bash
docker compose -f docker-compose.postgres.yml ps
```

Check the version:

```bash
docker compose -f docker-compose.postgres.yml exec -T postgres \
  psql -U foundgine -d foundgine_e2e -c 'select version();'
```

The container uses:

```text
image: pgvector/pgvector:pg17
host port: 55432
database: foundgine_e2e
user: foundgine
password: foundgine
```

`pgvector/pgvector:pg17` is a drop-in-compatible build of the official `postgres:17` image with the `pgvector` extension preinstalled. It is required by `Foundgine.Providers.Storage.PostgresVector`'s E2E tests (`PostgresVectorE2ETests`), which call `CREATE EXTENSION vector` — something a vanilla `postgres:17` image cannot satisfy.

The compose file uses a named Docker volume (`foundgine-postgres-data`), so data survives container restarts. Use the cleanup command below with `--volumes` to remove it when the test database is disposable.

## Run the tests

PowerShell:

```powershell
$env:FOUNDGINE_POSTGRES_CONNECTION_STRING="Host=localhost;Port=55432;Database=foundgine_e2e;Username=foundgine;Password=foundgine"
dotnet test .\src\csharp\tests\Foundgine.E2E.Tests\Foundgine.E2E.Tests.csproj --configuration Release --filter "FullyQualifiedName~Postgres"
```

Bash:

```bash
export FOUNDGINE_POSTGRES_CONNECTION_STRING='Host=localhost;Port=55432;Database=foundgine_e2e;Username=foundgine;Password=foundgine'
dotnet test src/csharp/tests/Foundgine.E2E.Tests/Foundgine.E2E.Tests.csproj --configuration Release --filter "FullyQualifiedName~Postgres"
```

## Java distributed-recovery tests

The Java recovery tests (`PostgresMutationExecutionLedgerTest`, `PostgresMutationRecoveryOwnershipTest` and `PostgresMutationRecoveryFailureInjectionTest` in `foundgine-providers`) read `FOUNDGINE_POSTGRES_JDBC_URL` and skip themselves when it is not set:

```bash
export FOUNDGINE_POSTGRES_JDBC_URL='jdbc:postgresql://localhost:55432/foundgine_e2e?user=foundgine&password=foundgine'
mvn -f src/java/pom.xml -pl foundgine-providers -am \
  -Dtest='PostgresMutationRecovery*Test,PostgresMutationExecutionLedgerTest' -Dsurefire.failIfNoSpecifiedTests=false verify
```

Use a throwaway database. The failure-injection tests that run the background worker delete every row of `foundgine_mutation_execution_ledger` first, because the worker scans all unresolved records. They refuse to run unless the database name contains `test`, `e2e`, `ci` or `scratch`.

CI runs them in the dedicated `java-recovery-postgres` job of `java-build.yml`, on a PostgreSQL 17 of its own, and fails the job if any of them executed no tests or skipped any. They are excluded from `java-postgres-e2e`, which does not set this variable. The failure-injection class counts as a security test for `tools/ci/verify_security_tests.py`, so a skip there also fails the penetration gate.

The C# counterpart of the failure-injection scenarios, `MutationRecoveryFailureInjectionTests` in `Foundgine.Security.Tests`, runs against an in-memory ledger that applies the same fence, so it needs no database and is run by the existing `security-semantic-penetration` job. There is no C# test of these scenarios against PostgreSQL yet.

## What the PostgreSQL tests prove

When these PostgreSQL tests execute and pass, they provide physical database evidence for:

- generated identity correlation;
- dependency levels;
- compiler-owned correlation;
- batched mutation execution;
- real PostgreSQL execution;
- the pgvector-backed lexical grounding pipeline — semantic contract → lexicon projection → embedding → pgvector index → nearest-neighbor retrieval → graph-constrained resolution (`PostgresVectorE2ETests`).

<p align="center"><img src="assets/pgvector-e2e-pipeline.svg" alt="pgvector E2E pipeline: semantic model, lexicon projection, embedding, pgvector index, nearest-neighbour retrieval and graph-constrained resolution"></p>

## Clean up

```bash
docker compose -f docker-compose.postgres.yml down --volumes --remove-orphans
```

## Measurement gate

Do not optimize the PostgreSQL compiler before collecting real PostgreSQL measurements.

The target matrix is:

```text
batch size: 1 / 10 / 50 / 500
depth:      1 / 2 / 3
```

Collect:

```text
planning time
execution time
shared buffer hit/read/write
temporary read/write
WAL bytes
join type
sorts
materialization
estimated rows
actual rows
actual loops
```

The goal is to find the expensive part from the PostgreSQL plan instead of guessing.

---

Next: [Testing](TESTING.md)
