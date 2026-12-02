# CoffeeBeanery / Three API Performance Benchmark

- Generated: `2026-12-02T08:31:44.1457439+00:00`
- Warm-up: `3s`
- Measurement: `10s`
- Request timeout: `5s`
- Readiness timeout: `120s`
- Drain timeout: `30s`
- Concurrency: `1, 8, 16, 32, 64`

## Results

| Operation | Target | Concurrency | Batch | RPS | Logical/s | p50 | p95 | p99 | CPU avg/max | MEM avg/max/end | Errors |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Query top 50 graph | Foundgine - provider-plan cache | 1 | 1 | 368.50 | 368.50 | 2.42 ms | 4.04 ms | 4.88 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - provider-plan cache | 8 | 1 | 2010.50 | 2010.50 | 3.71 ms | 6.23 ms | 8.15 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - provider-plan cache | 16 | 1 | 1864.10 | 1864.10 | 7.22 ms | 17.59 ms | 31.54 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - provider-plan cache | 32 | 1 | 2473.10 | 2473.10 | 12.11 ms | 23.41 ms | 29.71 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - provider-plan cache | 64 | 1 | 2666.20 | 2666.20 | 22.44 ms | 42.61 ms | 54.78 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 1 | 1 | 252.30 | 252.30 | 3.73 ms | 5.09 ms | 5.99 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 8 | 1 | 793.60 | 793.60 | 10.31 ms | 12.72 ms | 14.40 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 16 | 1 | 796.90 | 796.90 | 20.75 ms | 24.90 ms | 27.58 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 32 | 1 | 815.70 | 815.70 | 40.05 ms | 45.70 ms | 50.36 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 64 | 1 | 817.60 | 817.60 | 78.46 ms | 92.37 ms | 104.41 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 1 | 10 | 22.30 | 223.00 | 44.41 ms | 47.92 ms | 48.37 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 8 | 10 | 177.30 | 1773.00 | 44.33 ms | 48.89 ms | 51.21 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 16 | 10 | 349.20 | 3492.00 | 45.53 ms | 50.47 ms | 55.01 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 32 | 10 | 559.30 | 5593.00 | 53.84 ms | 87.21 ms | 123.47 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 64 | 10 | 607.20 | 6072.00 | 105.37 ms | 120.71 ms | 139.39 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 1 | 50 | 21.30 | 1065.00 | 46.92 ms | 50.67 ms | 52.79 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 8 | 50 | 167.30 | 8365.00 | 47.39 ms | 53.52 ms | 56.72 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 16 | 50 | 271.50 | 13575.00 | 58.20 ms | 67.17 ms | 81.00 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 32 | 50 | 272.20 | 13610.00 | 116.09 ms | 143.96 ms | 156.59 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - provider-plan cache | 64 | 50 | 277.70 | 13885.00 | 234.28 ms | 251.67 ms | 269.12 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 1 | 1 | 147.60 | 147.60 | 6.56 ms | 8.26 ms | 9.27 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 8 | 1 | 703.00 | 703.00 | 11.26 ms | 14.60 ms | 16.97 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 16 | 1 | 579.10 | 579.10 | 23.87 ms | 50.43 ms | 53.68 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 32 | 1 | 571.20 | 571.20 | 50.24 ms | 81.21 ms | 92.00 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 64 | 1 | 508.10 | 508.10 | 117.57 ms | 182.08 ms | 431.30 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 1 | 10 | 20.40 | 204.00 | 48.17 ms | 54.33 ms | 62.96 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 8 | 10 | 164.80 | 1648.00 | 48.21 ms | 53.12 ms | 56.26 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 16 | 10 | 328.80 | 3288.00 | 48.44 ms | 53.86 ms | 57.48 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 32 | 10 | 486.40 | 4864.00 | 64.67 ms | 81.91 ms | 102.46 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 64 | 10 | 528.60 | 5286.00 | 118.94 ms | 158.74 ms | 176.69 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 1 | 50 | 19.70 | 985.00 | 50.55 ms | 54.76 ms | 55.98 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 8 | 50 | 151.90 | 7595.00 | 51.31 ms | 63.57 ms | 76.64 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 16 | 50 | 253.80 | 12690.00 | 61.91 ms | 74.56 ms | 84.53 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 32 | 50 | 263.20 | 13160.00 | 119.61 ms | 161.14 ms | 177.58 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - provider-plan cache | 64 | 50 | 266.20 | 13310.00 | 222.67 ms | 353.28 ms | 387.73 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |

## Workloads

**MutationWholeGraph** creates one Customer, one CustomerBankingRelationship, one Contract and two Transactions in one GraphQL mutation. The child foreign keys are resolved from the parent operation results by Foundgine.

**QueryTop50** selects the first 50 customers and traverses Customer -> CustomerBankingRelationship -> Contract -> Transaction.

The Foundgine warm cache applies to the provider execution plan for the read/query workload. Mutation plans are compiled per request because their parameter values are intentionally dynamic.

Each warm-up and measurement phase has a hard wall-clock boundary. At phase expiry, new requests stop immediately and in-flight HTTP requests are cancelled. Cancelled requests at the phase boundary are not counted as errors or measured samples.

Requests that exceed the explicit request timeout are counted as timeouts. The benchmark no longer uses a 30-second HttpClient timeout to drain a phase.
