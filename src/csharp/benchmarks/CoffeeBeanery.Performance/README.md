# CoffeeBeanery Performance Benchmark

This benchmark is the reproducible performance harness for the CoffeeBeanery graph workload. It compares Foundgine with Hot Chocolate + EF Core against the same PostgreSQL fixture and the same GraphQL-shaped workloads.

## Current findings

The latest report set was recorded on **2 December 2026**. Each API ran alone against its own freshly created PostgreSQL volume, all three behind the same Keycloak instance, and each run covered the query, whole-graph mutation and upsert + select workloads at concurrency 1, 8, 16, 32 and 64. All 105 measured rows report zero errors (the error count includes request timeouts). Results at concurrency 32:

| Workload | Hot Chocolate + EF Core | Foundgine, no cache | Foundgine, provider-plan cache |
|---|---:|---:|---:|
| Query top 50 graph | 921.3 RPS, p95 53.2 ms | 2,613.9 RPS, p95 21.0 ms | 2,473.1 RPS, p95 23.4 ms |
| Whole-graph mutation, batch 1 | 800.6 RPS, p95 127.2 ms | 784.5 RPS, p95 57.8 ms | 815.7 RPS, p95 45.7 ms |
| Whole-graph mutation, batch 50 | 4,850 logical/s (97.0 RPS) | 14,040 logical/s (280.8 RPS) | 13,610 logical/s (272.2 RPS) |
| Upsert + select, batch 1 | 574.0 RPS, p95 119.5 ms | 725.0 RPS, p95 54.0 ms | 571.2 RPS, p95 81.2 ms |
| Upsert + select, batch 50 | 5,205 logical/s (104.1 RPS) | 11,640 logical/s (232.8 RPS) | 13,160 logical/s (263.2 RPS) |

What the set shows, across all concurrency levels:

1. **Query:** Foundgine reached 2.1 to 2.9 times the Hot Chocolate + EF Core throughput at every concurrency level, with lower p95 latency. The size of the gap depends on how the EF Core query is written; see [`EF-CORE-RELATIONAL-FIX.md`](EF-CORE-RELATIONAL-FIX.md) and the Hot Chocolate API source before quoting it.
2. **Single mutations (batch 1):** the three targets are within about 13% of each other (0.87 to 1.02 times Hot Chocolate) and all plateau near 800 requests per second from concurrency 8 upward. That is consistent with a limit shared by all three, outside the API layer. It has not been diagnosed, so this row says little about API efficiency.
3. **Batched mutations and upsert + select:** Foundgine reached 1.2 to 3.8 times the Hot Chocolate logical throughput at batch sizes 10 and 50. The exception is the warm arm in upsert + select at batch 1 above concurrency 8, which matched Hot Chocolate (0.95 to 1.02 times).
4. **Provider-plan cache:** this set shows no measurable benefit. Warm versus cold query throughput ranged from 0.87 to 1.03 times, and warm upsert + select at batch 1 was slower than cold from concurrency 16 upward (0.72 to 0.83 times). With one session per target the cause is not investigated, so this is not evidence either way about the cache. Request RPS and logical throughput must be kept distinct.

Limits of this set:

- One 10-second window per data point and one session per target, run in the order Hot Chocolate, Foundgine no cache, Foundgine provider-plan cache. Repeated sessions with rotated order have not been run.
- The load generator, the API under test and PostgreSQL share one host, and the host hardware is not recorded in the report files.
- Targets that complete more mutations leave a larger database for the later upsert + select workload.
- The Docker CPU and memory fields are zero in every row, so the set supports **no** CPU or memory comparison.
- The fixture is seeded and heavy-tailed (see below), so the numbers are specific to it and are not universal performance claims.

The reports from **15 August 2026** remain published for history. They used the uniform fixture and an earlier harness version, so they must not be compared with the December set. The full artifacts are in the [checked-in benchmark reports](../../../../docs-site/assets/coffee-beanery-benchmark/reports/query/) and on the [public performance evidence page](https://foundgine.io/performance/#coffeebeanery-performance) (also served at <https://foundgine.github.io/Foundgine/docs-site/performance/#coffeebeanery-performance>).

## Benchmark matrix

- PostgreSQL fixture: 1,000 customers with seeded, heavy-tailed fan-out bounded by 4 relationships per customer, 3 contracts per relationship and 4 transactions per contract (`COFFEEBEANERY_SEED`, default 20261202). Seeding the all-in-one stack with the default seed logged 1,429 relationships, 1,838 contracts and 2,571 transactions. Customer 1, the load-test target, always gets the full 4 relationships, 12 contracts and 48 transactions. `COFFEEBEANERY_SEED=0` restores the old uniform fixture (4,000 relationships, 12,000 contracts, 48,000 transactions) used by the 15 August reports.
- Query: top 50 customers with the full `Customer -> Relationship -> Contract -> Transaction` graph.
- Whole-graph mutation: nested graph create.
- Upsert + select: real upsert of existing deterministic customer rows followed by the exact same top-50/full-graph query.
- Concurrency: configurable; the pipeline default is 1, 8, 16, 32 and 64.
- Mutation/upsert batch sizes: 1, 10 and 50.
- Warm-up: 3 seconds.
- Measurement: 10 seconds.
- Request timeout: 5 seconds.
- Latency: p50, p95, p99.
- Throughput: HTTP RPS and logical/s where batching applies.
- Docker metrics: API-container CPU and memory are collected through `docker stats` when `BENCHMARK_DOCKER_CONTAINER` is set, which the query pipeline does. The current reports still contain zeros, so treat these fields as not measured until that is fixed.

## Important workload semantics

### Query

The standalone query is the canonical read workload. The same full graph is used by the corrected upsert + select workload.

### Mutation

A batch of 50 means one HTTP request represents 50 independent logical mutations. Therefore request RPS and logical/s answer different questions and both are reported.

### Upsert + select

The combined workload is one measured client operation:

![PlantUML diagram: README, diagram 1](assets/readme-plantuml-01.svg)

The stopwatch spans both HTTP calls. The upsert targets existing deterministic customers using `CustomerKey` as the conflict identity. This prevents the workload from degenerating into repeated inserts and ensures the following select reads the same graph shape as the standalone query benchmark.

Older benchmark rows labelled "Upsert + select" that actually used `createCustomer` are historical diagnostics and must not be mixed with the corrected baseline.

## Cache model

The current warm Foundgine configuration caches the **provider execution plan**. It does not cache database results.

That distinction matters:

![PlantUML diagram: README, diagram 2](assets/readme-plantuml-02.svg)

The next cache experiments should add a **result cache** and measure hit rate, hit/miss latency, CPU, memory and PostgreSQL load. A result-cache hit can potentially avoid database execution and much of the downstream materialization cost, which is a fundamentally different optimization from caching the provider plan.

The benchmark should also add a **FASTER-backed cache provider** as a concrete alternative. FASTER is a future experiment, not a performance claim.

## Run

From `src/csharp/benchmarks/CoffeeBeanery.Performance`:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
.\run-query.ps1
```

`run-query.ps1` calls `pipelines/query.ps1`, which builds the three images, starts one Keycloak container for the whole run and then measures each target on its own: a fresh PostgreSQL volume, one API, and a load generator on the host that runs the query, mutation and upsert + select workloads against that API. Reports are written to `reports/query/<target>/`. Keycloak listens on host port 8081 (or `COFFEEBEANERY_KEYCLOAK_PORT`), so stop the all-in-one stack first.

The load generator measures one target per process and requires `BENCHMARK_TARGET_NAME` and `BENCHMARK_TARGET_URL`. It accepts:

```text
BENCHMARK_CONCURRENCY=1,8,16,32,64
BENCHMARK_BATCH_SIZES=1,10,50
BENCHMARK_WARMUP_SECONDS=3
BENCHMARK_DURATION_SECONDS=10
```

**Pipelines not yet migrated.** `pipelines/mutation.ps1`, `pipelines/update.ps1`, `compose/mutation.yml` and `compose/update.yml` still use the older single-loader variables (`BENCHMARK_HC_URL` and similar), so the current load generator rejects them. `run-benchmarks.ps1` still runs them after the query suite, so use `run-query.ps1` until they are migrated or removed. The query pipeline already covers all three workloads.

**All-in-one stack.** `docker compose -f docker-compose.benchmark.yml up -d --build` starts PostgreSQL, Keycloak, the three APIs and three loaders (`loader-hotchocolate`, `loader-foundgine-cold`, `loader-foundgine-warm`). The loaders start together and compete for the same CPU, memory and PostgreSQL, so use this stack to check that seeding, authentication and the APIs work, not for numbers you publish. To run the loaders one after another, start them individually with `up -d --no-deps loader-hotchocolate` and so on.

## Interpreting the numbers

- **RPS** = completed HTTP requests per second.
- **logical/s** = RPS × logical batch size.
- Latency is per HTTP request. A batch-50 request therefore has one latency sample representing all 50 logical operations in that request.
- Docker CPU is expressed as a percentage across logical CPUs, so values above 100% are normal.

Do not compare batch sizes using HTTP RPS alone.

## Where to go next

The next benchmark cycle should answer four questions:

1. Do the December results hold across repeated sessions with the target order rotated?
2. What limits single-request mutations near 800 requests per second for every target?
3. At what payload size does result caching become valuable, and what is the effect of plan cache plus result cache together?
4. Does a FASTER-backed cache change throughput, memory or PostgreSQL pressure enough to justify its complexity?

For the full findings and limitations, see [the checked-in benchmark reports](../../../../docs-site/assets/coffee-beanery-benchmark/reports/query/).

## Current benchmark status — 2026-12-02

The latest checked-in benchmark baseline is the report set recorded on 2 December 2026 (the `20261202-*` files). It includes the query, whole-graph mutation and upsert + select workloads for all three targets, with zero errors. Docker CPU and memory fields are zero and must not be interpreted as measured resource comparisons. Performance and PostgreSQL E2E correctness results are tracked separately.

## Public website evidence

The published benchmark evidence is linked from the [Foundgine performance page](https://foundgine.io/performance/#coffeebeanery-performance), also served at <https://foundgine.github.io/Foundgine/docs-site/performance/#coffeebeanery-performance>. The `reports/` folder in this directory is git-ignored; the checked-in copies live under [`docs-site/assets/coffee-beanery-benchmark/reports/`](../../../../docs-site/assets/coffee-beanery-benchmark/reports/), and the page reads `reports-index.json` from there. To refresh the website assets after producing new reports, run `./publish-site-reports.ps1` from this directory. The publisher **replaces** the site reports folder with whatever is in the local `reports/` folder, so keep every report you want to stay published (including the 15 August set) in that folder first. It also runs `validate-site-publication.ps1`, which checks this README for the performance-page link above. `run-benchmarks.ps1` invokes the publisher after all of its suites complete successfully.

## Fluent model and random seed (December 2026)

- `Foundgine.CoffeeBeanery.BenchmarkApi/CoffeeBeaneryModel.cs` (and the Run4 `MCP.Foundgine` copy) replaces the hand-built `MetadataRegistry`. Three relationship declarations, four `ToTable` calls and four `FoundgineIdentityEntityMap<T>` registrations; keys and foreign keys come from conventions. The semantic model is `metadata.Discover()`. The 2 December 2026 report set was measured with this model.
- `CoffeeBeanery.Database` now seeds random, heavy-tailed fan-out by default (`COFFEEBEANERY_SEED`, default 20261202): relationships per customer, contracts per relationship and transactions per contract are random up to the `*_PER_*` bounds, with at least 1000 rows per entity. Customer 1 (the load-test target) always gets the full bound. `COFFEEBEANERY_SEED=0` restores the old uniform fixture.


## Authentication: one Keycloak for both arms

The Hot Chocolate arm and the Foundgine arms validate bearer tokens from the SAME Keycloak instance (realm `coffeebeanery`, audience
`coffeebeanery-api`). The API hosts do the same per-request token work (signature, expiry, issuer, audience); Foundgine's own
authorization policy stays allow-all, as before. Authentication is on when `Keycloak__Authority` is set and off otherwise.

* Query pipeline: `pipelines/query.ps1` starts one Keycloak container for the run (port `${COFFEEBEANERY_KEYCLOAK_PORT:-8081}`), attaches each API to its network, passes the `Keycloak__*` settings to the API containers and the `BENCHMARK_KEYCLOAK_*` settings to the load generator, which fetches and caches its token.
* All-in-one: `docker-compose.benchmark.yml` already contains the Keycloak service, and each loader fetches and caches its token
  (`BENCHMARK_KEYCLOAK_*`). Keycloak is published on `${COFFEEBEANERY_KEYCLOAK_PORT:-8081}`.
* Scenario stacks: `compose/query.yml`, `compose/mutation.yml` and `compose/update.yml` still define the older single loader and are not migrated (see Run).
* fpbench: `tools/foundgine-perf/configs/coffeebeanery.json` has an `auth` block and every CoffeeBeanery scenario runs as user `bench`.
* Realm: `python3 tools/foundgine-perf/keycloak/gen_coffeebeanery_realm.py` (user `bench`, password `dev-password`; dev only).
* Kubernetes with KEDA: `deploy/keda` (see its README).
