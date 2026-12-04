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

### Local scale-out experiment

`run-scale-test.ps1` runs the whole scale-out experiment on one machine with Docker Desktop: it builds the images, starts PostgreSQL (seeded once), Redis, N API replicas and an nginx load balancer, then runs the load generator for each replica count, cache mode (`local` or `shared`) and concurrency level, samples Docker CPU and memory of all replicas on the host, and writes `reports/scale/<timestamp>/scale-summary.md` and `.csv`. `.\run-scale-test.ps1 -Quick` is a short smoke run (1 and 2 replicas). Everything shares one machine and replica counts are fixed, so it shows relative behaviour (local vs shared, 1 vs N replicas), not absolute capacity and not KEDA autoscaling. For the Kubernetes version see `deploy/keda/`.

#### Result-cache request path and batches (`Foundgine.CoffeeBeanery.BenchmarkApi`)

- **Cache read in parallel with authentication and authorization.** For a request body that an authorized caller has run before, the API starts the cache read before authentication. The rows are used only if this caller then passes authentication and authorization and produces exactly the same result keys; otherwise they are discarded. `/stats` reports `prefetchReused` (HTTP requests). Disable with `ResultCache__Prefetch=false` (`-NoPrefetch`).
- **A fully cached request never opens a PostgreSQL connection**, and Redis calls do not block threads.
- **Batches.** A query may carry N aliased root fields (`query { q1: customer(...) {...} q2: customer(...) {...} }`). Each field is authorized and cached on its own; the cache is read in one round trip (100 keys per Redis script), identical fields are executed once, and only misses go to PostgreSQL. `BENCHMARK_BATCH_SIZES` (or `-BatchSizes`) drives both the mutation workloads and `QueryRepeatedPool`. Limits: `GraphQL__MaxBatchSize` (1000), `GraphQL__MaxAllowedFields` (50000), `GraphQL__MaxRequestBytes` (4 MiB).
- Hit rate and cache statistics count logical queries; RPS counts HTTP requests (queries/s = RPS x batch). Large batches at high concurrency queue a lot of work per replica (500 x 128 = 64,000 queries in flight), so lower the concurrency or raise `-RequestTimeoutSeconds`.

### Repeated-query cache workload (`QueryRepeatedPool`), 2 December 2026

The top-50 query sends one identical query, so every warm request is a cache hit. To test the provider-plan cache where it can also miss and evict, a second workload draws single-customer graph queries from a seeded pool with a Zipf-skewed distribution. Each (customer, selection set) pair is a distinct cache key, the cold and warm arms receive the same per-worker request sequence, and each concurrency level starts from an empty warm cache. The hit rate is counted on the server for the measurement phase. This workload runs Foundgine cold against warm only: the Hot Chocolate arm has no `where` filter. Method and run instructions: [`docs/REPEATED-QUERY-CACHE-BENCHMARK.md`](docs/REPEATED-QUERY-CACHE-BENCHMARK.md).

This set is a quick run (`run-pool-matrix.ps1 -Quick`): pool sizes 1 and 500, Zipf `s` of 0 and 1.0, one repeat, concurrency 1, 8, 16, 32 and 64. Warm-to-cold throughput ratio (warm RPS divided by cold RPS):

| Pool | Zipf s | Warm hit rate | C=1 | C=8 | C=16 | C=32 | C=64 | RPS at C=32, cold / warm |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 0 | 100% | 1.00 | 0.93 | 0.91 | 1.01 | 1.00 | 3,798 / 3,844 |
| 1 | 1.0 | 100% | 1.01 | 0.95 | 1.01 | 0.95 | 1.19 | 4,135 / 3,923 |
| 500 | 0 | 50.1 to 51.2% | 0.99 | 1.00 | 1.07 | 1.04 | 1.09 | 4,190 / 4,339 |
| 500 | 1.0 | 82.0 to 82.4% | 1.00 | 1.00 | 1.03 | 0.97 | 1.02 | 4,504 / 4,374 |

What the set shows:

1. **The hit rate behaves as designed.** A pool of 1 gives 100%. A uniform pool of 500 against the 256-entry FIFO cache gives about 51%, close to 256 / 500. A Zipf pool of 500 with `s = 1.0` gives about 82%.
2. **No consistent throughput effect.** Across the 20 warm/cold pairs the ratio ranged from 0.91 to 1.19 with a median of 1.00, and the warm arm was slower in 8 of them. Even at a 100% hit rate there is no gain. The 1.19 comes from a cold row that was itself unusually slow (3,551 RPS, p99 55.4 ms), so it is more likely run noise than a cache effect. In the two partial-hit rows the warm arm was between 0.97 and 1.09 times cold, with the larger values at concurrency 16 and above.
3. **Interpretation.** A cache hit skips only provider compilation; resolution, authorization, planning, the PostgreSQL round trip and result shaping still run on every request. These results are consistent with compilation being a small share of the cost of these single-customer queries, in line with [`docs/CACHE-BENCHMARK-NOTES.md`](docs/CACHE-BENCHMARK-NOTES.md), but this set does not measure that share, so it does not establish the cause.

Limits of this set:

- One 10-second window per data point and one repeat. Differences of the size seen here cannot be separated from run-to-run noise. Pool sizes 50 and 5000 and repeated runs (`run-pool-matrix.ps1` without `-Quick`) have not been run.
- The cold arm ran first, then the warm arm, each against its own freshly created PostgreSQL volume. Order was not rotated.
- The published artifact is [`summary.csv`](../../../../docs-site/assets/coffee-beanery-benchmark/reports/query-pool/20261202-220657/summary.csv), re-entered from the console summary because the raw JSON, CSV and Markdown reports of this run were not retained. The summary printed by the script does not include the error counts, so this set does not support a zero-error statement.
- The Docker CPU and memory fields were zero, so there is no CPU or memory comparison. The host is shared by the load generator, the API and PostgreSQL, and its hardware is not recorded.
- These numbers come from a different workload (single-customer queries) than the top-50 results above and must not be compared with them.

### Local scale-out result: process-local vs Redis-shared result cache, 3 December 2026

`run-scale-test.ps1` was run with 1, 2, 4 and 8 replicas, both cache modes, concurrency 32 and 128 and batch sizes 1, 10, 50, 100 and 500: 80 cells, 40 local/shared pairs. Every cell reported 0 errors and every cell was answered by all of its replicas. The published artifact is [`summary.csv`](../../../../docs-site/assets/coffee-beanery-benchmark/reports/scale/20261203-143254/summary.csv), re-entered from the console summary (see the limits below).

In `local` mode each replica keeps its own result cache; in `shared` mode one Redis cache serves all replicas. Redis runs in both modes (it aggregates the statistics), so the modes differ only in where cached rows live. The workload is `QueryRepeatedPool` behind a round-robin nginx, read-only, with the result cache cleared at the start of each cell.

Throughput of `shared` divided by `local` (HTTP requests per second; above 1.00 means shared was faster), concurrency 32:

| Replicas | Batch 1 | Batch 10 | Batch 50 | Batch 100 | Batch 500 |
|---:|---:|---:|---:|---:|---:|
| 1 | 1.25 | 0.76 | 0.62 | 0.55 | 0.78 |
| 2 | 1.09 | 1.02 | 0.97 | 0.64 | 0.67 |
| 4 | 1.01 | 0.86 | 0.96 | 0.96 | 0.67 |
| 8 | 1.05 | 0.98 | 0.97 | 0.96 | 0.79 |

Concurrency 128:

| Replicas | Batch 1 | Batch 10 | Batch 50 | Batch 100 | Batch 500 |
|---:|---:|---:|---:|---:|---:|
| 1 | 0.64 | 0.45 | 0.45 | 0.45 | 0.41 |
| 2 | 0.67 | 0.54 | 0.51 | 0.55 | 0.52 |
| 4 | 0.81 | 0.63 | 0.49 | 0.55 | 0.59 |
| 8 | 0.71 | 0.58 | 0.67 | 0.63 | 0.66 |

What the set shows:

1. **Shared did not beat local on throughput in this setup.** Shared was faster in 5 of the 40 pairs, all at concurrency 32 with batch 1 or 10 (ratios 1.01 to 1.25). In the other 35 it was slower. The median ratio was 0.67. All 20 pairs at concurrency 128 were below 1 (range 0.41 to 0.81).
2. **Tail latency was the one place shared looked better.** At concurrency 32 with batch 1 or 10, shared had the lower p99 in all 8 cells (0.53 to 0.92 times local), including 3 where its throughput was lower. Across all 40 pairs shared had the lower p99 in 11 (10 at concurrency 32, 1 at 128), and the 0.99 ratio among them is within noise.

| Replicas | Batch | Local RPS | Shared RPS | Local p99 ms | Shared p99 ms |
|---:|---:|---:|---:|---:|---:|
| 1 | 1 | 2,772 | 3,460 | 79.4 | 67.6 |
| 1 | 10 | 2,204 | 1,667 | 82.4 | 76.1 |
| 2 | 1 | 4,399 | 4,799 | 56.9 | 44.6 |
| 2 | 10 | 2,457 | 2,514 | 76.5 | 55.0 |
| 4 | 1 | 5,364 | 5,426 | 37.1 | 19.5 |
| 4 | 10 | 4,151 | 3,567 | 49.6 | 32.1 |
| 8 | 1 | 3,784 | 3,978 | 34.3 | 23.0 |
| 8 | 10 | 3,438 | 3,362 | 37.4 | 28.0 |

3. **The hit rates were nearly identical, so there was no hit-rate gap for shared to exploit.** Local was at 100% in all but 5 cells, all batch 1 (lowest 97.3% at 8 replicas, concurrency 32). Shared was at 100% in all but 2 cells, both batch 500 at concurrency 128 (76.2% at 1 replica, 98.6% at 2). The expectation that per-replica caches would miss more as replicas are added shows up only at batch 1 and only slightly. This is consistent with the pool being small enough for each replica to warm within the warm-up period; this run did not test a larger pool, TTL expiry or cache eviction.
4. **Scaling was limited in both modes and the cause is not established.** At batch 1 and concurrency 32 throughput peaked at 4 replicas and fell at 8 (local 5,364 to 3,784; shared 5,426 to 3,978). Reported cluster CPU (the sum over replicas only; 100 = one core) at 8 replicas and batch 1 was 290 to 396 against a limit of 800, so the replicas were not CPU-saturated. The host also ran the load generator, nginx, PostgreSQL and Redis, and their CPU was not sampled.
5. **Batch 50 and 100 at concurrency 32 sit on a latency floor.** From 2 replicas upward p50 was 45 to 52 ms in both modes and throughput was flat (about 670 to 700 requests per second at batch 50). Those cells do not distinguish replica counts or cache modes, and their cause was not investigated.
6. **Batch 500 scaled best and was also the least stable.** At concurrency 32 local went from 37.9 to 349.8 requests per second (1 to 8 replicas) and shared from 29.5 to 275.2, which is 174,900 and 137,575 queries per second at 8 replicas. p99 was 1.0 to 2.9 seconds there, and up to 21.9 seconds at concurrency 128 (shared, 2 replicas). The shared hit rate of 76.2% at 1 replica and concurrency 128 (p99 17.4 s, 0 errors) is unexplained: the logs and Redis diagnostics for that cell were not reviewed. Twelve cells report a scaling efficiency above 100%, which here reflects a queued single-replica baseline (batch 500 p50 was 694 ms and 906 ms at concurrency 32) rather than super-linear scaling.

Consistency across replicas (a design property, not something this set measured):

- **Shared:** all replicas read and write one Redis cache, and an invalidation is a generation bump in that cache that completes before the mutation returns. A read on any replica afterwards misses, so the replicas cannot disagree about what is cached.
- **Local:** each replica holds its own copy, so replicas are not in sync with each other. In the benchmark API a successful mutation clears only the cache of the replica that served it; the other replicas keep serving their cached rows until the TTL expires. With `PropagatingResultCache` and a broker the other replicas converge when the invalidation event arrives, and until then staleness is bounded by the TTL ([`docs/RESULT-CACHE.md`](../../../../docs/RESULT-CACHE.md)).
- Both modes still serve rows for writes made outside Foundgine until the TTL expires, unless invalidation is called explicitly, and the shared cache depends on its Redis primary (a failover that rolls back the generation key can expose stale entries, see `docs/RESULT-CACHE.md`).
- This benchmark ran no mutations, so it did not measure staleness or read-after-write behaviour in either mode. The statements above come from the implementation and its documentation, which cites in-process tests with simulated replicas, not from this run.

Limits of this set:

- One measurement window and one repeat per cell, so differences of the size seen in the batch 1 and 10 cells (ratios 1.01 to 1.25) cannot be separated from run-to-run noise. The run order of the cells was not rotated or recorded.
- The console table does not include the run settings. The pool (500, Zipf `s = 1.0`, seed 20261202), 3 s warm-up and 20 s measurement are the values printed in the run header of the preceding single-replica run and are assumed here; confirm them against `scale-summary.md`. The result-cache TTL (default 30 s) and per-replica CPU limit (default 1) are also assumed.
- The script printed 2 warnings that were not reviewed, so this set does not support a statement that the run was free of them. The raw JSON, CSV and Markdown reports were not retained.
- The console table does not include the wrong-result probe output. The benchmark API in this repository builds the compiler with `OptionalChildRelationships = true`, but whether the images for this run were built with that change is unconfirmed, so it is not confirmed that every query in the pool returned non-empty data. The earlier probe found 8 of 10 batch fields non-empty with the old INNER JOIN.
- Everything ran on one host (load generator, nginx, PostgreSQL, Redis, all replicas); the hardware is not recorded. Treat the numbers as relative within this set. This is not Kubernetes or KEDA autoscaling.
- The workload is read-only with a fixed key set. It does not exercise what a shared cache is designed for: read-after-write consistency across replicas after a mutation (a local cache is only cleared on the replica that served the write; other replicas converge by TTL or an invalidation event, see [`docs/RESULT-CACHE.md`](../../../../docs/RESULT-CACHE.md)), a cache larger than one process, or a freshly started replica that finds a warm cache. This set neither supports nor contradicts those properties.
- These numbers come from a different workload shape (batched pool queries behind a load balancer) than the top-50 and single-query results above and must not be compared with them.

## Benchmark matrix

- PostgreSQL fixture: 1,000 customers with seeded, heavy-tailed fan-out bounded by 4 relationships per customer, 3 contracts per relationship and 4 transactions per contract (`COFFEEBEANERY_SEED`, default 20261202). Seeding the all-in-one stack with the default seed logged 1,429 relationships, 1,838 contracts and 2,571 transactions. Customer 1, the load-test target, always gets the full 4 relationships, 12 contracts and 48 transactions. `COFFEEBEANERY_SEED=0` restores the old uniform fixture (4,000 relationships, 12,000 contracts, 48,000 transactions) used by the 15 August reports.
- Query: top 50 customers with the full `Customer -> Relationship -> Contract -> Transaction` graph.
- Repeated-query pool (`QueryRepeatedPool`, opt-in): single-customer graph queries drawn from a seeded, Zipf-skewed pool, Foundgine cold versus warm only, with the server-side cache hit rate reported. See [`docs/REPEATED-QUERY-CACHE-BENCHMARK.md`](docs/REPEATED-QUERY-CACHE-BENCHMARK.md).
- Whole-graph mutation: nested graph create.
- Upsert + select: real upsert of existing deterministic customer rows followed by the exact same top-50/full-graph query.
- Concurrency: configurable; the pipeline default is 1, 8, 16, 32 and 64.
- Mutation/upsert batch sizes: 1, 10 and 50.
- Warm-up: 3 seconds.
- Measurement: 10 seconds.
- Request timeout: 5 seconds.
- Latency: p50, p95, p99.
- Throughput: HTTP RPS and logical/s where batching applies.
- Docker metrics: API-container CPU and memory are collected through `docker stats` when `BENCHMARK_DOCKER_CONTAINER` is set, which the query pipeline does. The checked-in reports up to 2 December 2026 contain zeros because of a harness bug (fixed, see the CHANGELOG), so they do not support a CPU or memory comparison; re-run to get real values. The collector now prints a warning with the first error when it gets no samples. It needs the `docker` CLI and socket, so it works for the host-run query pipeline but not inside the containerised loaders (mutation, update, `docker-compose.benchmark.yml`), where the fields stay unmeasured.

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

### Repeated-query cache workload

From `src/csharp/benchmarks/CoffeeBeanery.Performance`, with Docker running:

```powershell
.\run-pool-matrix.ps1 -Quick      # pools 1 and 500, one repeat
.\run-pool-matrix.ps1             # pools 1, 50, 500 and 5000 x Zipf 0 and 1.0 x 3 repeats (hours)
```

Pool-only runs skip Hot Chocolate and write to `reports/query/foundgine-cold-pool` and `reports/query/foundgine-warm-pool`; the script collects them under `reports/pool-matrix/<timestamp>/` with a median `summary.csv`. The load generator reads `BENCHMARK_OPERATIONS` (default `QueryTop50,MutationWholeGraph,MutationThenQuery`), `BENCHMARK_POOL_SIZE`, `BENCHMARK_POOL_ZIPF_S`, `BENCHMARK_POOL_SEED` and `BENCHMARK_POOL_CUSTOMERS`. The Foundgine benchmark API exposes `GET /stats` and `POST /stats/reset?clearCache=true|false` for the hit-rate counters.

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
5. Does the repeated-query result hold across the full matrix (pool sizes 50 and 5000, three or more repeats, rotated arm order)?

For the full findings and limitations, see [the checked-in benchmark reports](../../../../docs-site/assets/coffee-beanery-benchmark/reports/query/).

## Current benchmark status — 2026-12-02

The latest checked-in benchmark baseline is the report set recorded on 2 December 2026 (the `20261202-*` files). It includes the query, whole-graph mutation and upsert + select workloads for all three targets, with zero errors. Docker CPU and memory fields are zero and must not be interpreted as measured resource comparisons. Performance and PostgreSQL E2E correctness results are tracked separately.

## Public website evidence

The published benchmark evidence is linked from the [Foundgine performance page](https://foundgine.io/performance/#coffeebeanery-performance), also served at <https://foundgine.github.io/Foundgine/docs-site/performance/#coffeebeanery-performance>. The `reports/` folder in this directory is git-ignored; the checked-in copies live under [`docs-site/assets/coffee-beanery-benchmark/reports/`](../../../../docs-site/assets/coffee-beanery-benchmark/reports/), and the page reads `reports-index.json` from there. To refresh the website assets after producing new reports, run `./publish-site-reports.ps1` from this directory. The publisher **replaces** the site reports folder with whatever is in the local `reports/` folder, so keep every report you want to stay published (including the 15 August set) in that folder first. It also runs `validate-site-publication.ps1`, which checks this README for the performance-page link above. `run-benchmarks.ps1` invokes the publisher after all of its suites complete successfully.

## Fluent model and random seed (December 2026)

- `Foundgine.CoffeeBeanery.BenchmarkApi/CoffeeBeaneryModel.cs` (and the Run4 `MCP.Foundgine` copy) replaces the hand-built `MetadataRegistry`. Three relationship declarations, four `ToTable` calls and four `FoundgineIdentityEntityMap<T>` registrations; keys and foreign keys come from conventions. The semantic model is `metadata.Discover()`. The 2 December 2026 report set was measured with this model.
- `CoffeeBeanery.Database` now seeds random, heavy-tailed fan-out by default (`COFFEEBEANERY_SEED`, default 20261202): relationships per customer, contracts per relationship and transactions per contract are random up to the `*_PER_*` bounds, with at least 1000 rows per entity. Customer 1 (the load-test target) always gets the full bound. `COFFEEBEANERY_SEED=0` restores the old uniform fixture.


## Semantic authorization in the Foundgine arm

The CoffeeBeanery benchmark isolates execution and cache overhead; it is not a business-authorization comparison. The Foundgine API therefore retains the historical unrestricted semantic behavior, now expressed through `CoffeeBeaneryModel.Authorization<CoffeeBeaneryBenchmarkActor>(...)` and the explicit `benchmark` role instead of `AllowAllSemanticAuthorizationPolicy`.

The declaration grants read access to the four benchmark entities, their three graph relationships, and create/update/delete operations. The benchmark principal is a fixed in-process identity and is never projected from request data. Keycloak remains a separate HTTP authentication gate: when enabled, both API arms validate the same issuer and audience, while semantic policy cost remains comparable and intentionally unrestricted.
Run its focused parity checks with `dotnet test Foundgine.CoffeeBeanery.BenchmarkApi.Tests/Foundgine.CoffeeBeanery.BenchmarkApi.Tests.csproj` from this directory. The tests cover entity, field and relationship reads/writes plus rejection of an undeclared role.

**Benchmark comparability:** this changes the Foundgine arm from the minimal `AllowAllSemanticAuthorizationPolicy` implementation to the compiled fluent policy. The authorization behavior remains intentionally unrestricted, but the policy-evaluation cost changes. Existing reports are historical results from the previous implementation; rerun both arms under the same conditions before publishing a new direct performance comparison.

## Authentication: one Keycloak for both arms

The Hot Chocolate arm and the Foundgine arms validate bearer tokens from the SAME Keycloak instance (realm `coffeebeanery`, audience
`coffeebeanery-api`). The API hosts do the same per-request token work (signature, expiry, issuer, audience). Foundgine's semantic
authorization is the explicit benchmark-role declaration described above; it intentionally preserves the previous allow-all workload.
Authentication is on when `Keycloak__Authority` is set and off otherwise.

* Query pipeline: `pipelines/query.ps1` starts one Keycloak container for the run (port `${COFFEEBEANERY_KEYCLOAK_PORT:-8081}`), attaches each API to its network, passes the `Keycloak__*` settings to the API containers and the `BENCHMARK_KEYCLOAK_*` settings to the load generator, which fetches and caches its token.
* All-in-one: `docker-compose.benchmark.yml` already contains the Keycloak service, and each loader fetches and caches its token
  (`BENCHMARK_KEYCLOAK_*`). Keycloak is published on `${COFFEEBEANERY_KEYCLOAK_PORT:-8081}`.
* Scenario stacks: `compose/query.yml`, `compose/mutation.yml` and `compose/update.yml` still define the older single loader and are not migrated (see Run).
* fpbench: `tools/foundgine-perf/configs/coffeebeanery.json` has an `auth` block and every CoffeeBeanery scenario runs as user `bench`.
* Realm: `python3 tools/foundgine-perf/keycloak/gen_coffeebeanery_realm.py` (user `bench`, password `dev-password`; dev only).
* Kubernetes with KEDA: `deploy/keda` (see its README).
