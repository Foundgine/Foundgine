# Repeated-query cache workload (`QueryRepeatedPool`)

Purpose: compare **Foundgine - no cache** and **Foundgine - provider-plan cache** on a workload where the cache can
miss, evict and hit in a controlled, reproducible way. The existing `QueryTop50` workload sends one identical query,
so after the first request every warm request is a hit. That is the best case for the cache, not a typical one.

## How the randomness works

The provider-plan cache key is the plan *shape* with pagination parameterized, but **filter values are part of the
key**. The workload therefore uses a pool of distinct queries:

- Each pool entry is one `customer(first: 1, where: { firstName: { eq: "Customer<n>" } })` query with one of five
  selection sets (flat fields, + relationship, + contract, full graph). Every entry targets a customer that exists in
  the fixture, so entries cost about the same in PostgreSQL and differ only in their cache key.
- Entries are drawn with a seeded **Zipf** distribution (`s = 0` is uniform, `s = 1` is a typical hot-set skew).
- Pool contents and every worker's pick sequence derive from `BENCHMARK_POOL_SEED`. The cold and warm runs receive
  the same per-worker request sequence. Warm-up and measurement use different streams.
- The cache (capacity 256, FIFO) is replaced with an empty one before each concurrency level's warm-up, and the hit
  counters are reset after warm-up. The reported **cache hit %** is the server-side count for the measurement phase:
  `GetOrAdd` invokes its factory only on a miss, so hits = requests - factory invocations.

Expected shape (confirm with the reported hit %, do not assume): pool 50-200 is near 100% hits; pool 500-1000 with
`s = 1` is partial hits plus evictions; pool 5000 with `s = 0` is close to 0% hits, which should perform about like
no cache.

## Run

Pool-only runs skip Hot Chocolate (its schema has no `where` filter) and write to `reports/query/foundgine-*-pool`.

```powershell
$env:BENCHMARK_OPERATIONS  = "QueryRepeatedPool"
$env:BENCHMARK_POOL_SIZE   = "500"     # distinct queries, max = customers x 5
$env:BENCHMARK_POOL_ZIPF_S = "1.0"     # 0 = uniform
$env:BENCHMARK_POOL_SEED   = "20261202"
$env:BENCHMARK_POOL_CUSTOMERS = "1000" # must not exceed COFFEEBEANERY_CUSTOMERS of the fixture
.\run-query.ps1
```

Run a small matrix, for example pool size 50 / 500 / 5000 x `s` 0 / 1.0, and repeat each cell several times.

## Caveats

- A hit skips only provider compilation. Resolution, authorization, planning, the PostgreSQL round trip and result
  shaping still run, so the expected gain is modest and may be inside run-to-run noise. Report medians of repeats.
- These queries select one customer and are cheap in the database, so compile time is a larger share of the total
  than in the top-50 graph. Compare both before drawing conclusions.
- The filter is on `firstName` (unique per seeded customer, `Customer<n>`), not `customerKey`: the query adapter
  passes string filter values through unchanged, so a GUID literal is rejected for the `Guid` field (the mutation
  adapter converts strings to `Guid`, the query adapter does not).
- The API exposes `GET /stats` and `POST /stats/reset?clearCache=true|false`. They are benchmark-only and
  unauthenticated (counters only).
