# CoffeeBeanery / Three API Performance Benchmark

- Generated: `2026-12-02T08:14:16.5323930+00:00`
- Warm-up: `3s`
- Measurement: `10s`
- Request timeout: `5s`
- Readiness timeout: `120s`
- Drain timeout: `30s`
- Concurrency: `1, 8, 16, 32, 64`

## Results

| Operation | Target | Concurrency | Batch | RPS | Logical/s | p50 | p95 | p99 | CPU avg/max | MEM avg/max/end | Errors |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Query top 50 graph | Hot Chocolate + EF Core | 1 | 1 | 134.20 | 134.20 | 5.97 ms | 13.60 ms | 17.25 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Hot Chocolate + EF Core | 8 | 1 | 833.10 | 833.10 | 9.00 ms | 14.21 ms | 17.46 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Hot Chocolate + EF Core | 16 | 1 | 894.70 | 894.70 | 16.98 ms | 28.06 ms | 34.93 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Hot Chocolate + EF Core | 32 | 1 | 921.30 | 921.30 | 33.94 ms | 53.22 ms | 62.74 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Hot Chocolate + EF Core | 64 | 1 | 923.90 | 923.90 | 68.98 ms | 98.68 ms | 115.56 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 1 | 1 | 279.30 | 279.30 | 3.46 ms | 4.15 ms | 4.65 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 8 | 1 | 914.20 | 914.20 | 6.42 ms | 21.44 ms | 32.38 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 16 | 1 | 830.80 | 830.80 | 11.10 ms | 61.35 ms | 95.48 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 32 | 1 | 800.60 | 800.60 | 25.91 ms | 127.17 ms | 197.46 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 64 | 1 | 816.30 | 816.30 | 52.67 ms | 242.82 ms | 382.87 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 1 | 10 | 15.90 | 159.00 | 62.57 ms | 66.00 ms | 68.98 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 8 | 10 | 127.30 | 1273.00 | 67.85 ms | 100.37 ms | 112.67 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 16 | 10 | 295.60 | 2956.00 | 45.70 ms | 76.68 ms | 100.26 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 32 | 10 | 328.50 | 3285.00 | 95.47 ms | 138.35 ms | 202.87 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 64 | 10 | 375.60 | 3756.00 | 158.51 ms | 280.22 ms | 400.38 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 1 | 50 | 9.40 | 470.00 | 103.52 ms | 125.47 ms | 142.30 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 8 | 50 | 53.20 | 2660.00 | 150.19 ms | 161.54 ms | 167.31 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 16 | 50 | 81.20 | 4060.00 | 191.11 ms | 242.96 ms | 253.01 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 32 | 50 | 97.00 | 4850.00 | 316.58 ms | 394.84 ms | 814.02 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Hot Chocolate + EF Core | 64 | 50 | 113.40 | 5670.00 | 521.80 ms | 1236.84 ms | 1319.25 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 1 | 1 | 93.30 | 93.30 | 9.68 ms | 17.37 ms | 35.53 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 8 | 1 | 413.80 | 413.80 | 15.87 ms | 41.48 ms | 51.76 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 16 | 1 | 565.00 | 565.00 | 26.56 ms | 45.50 ms | 58.01 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 32 | 1 | 574.00 | 574.00 | 47.97 ms | 119.50 ms | 168.52 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 64 | 1 | 532.10 | 532.10 | 94.66 ms | 305.21 ms | 446.45 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 1 | 10 | 14.30 | 143.00 | 69.35 ms | 75.41 ms | 81.50 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 8 | 10 | 103.00 | 1030.00 | 75.79 ms | 99.24 ms | 106.41 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 16 | 10 | 158.80 | 1588.00 | 99.81 ms | 126.42 ms | 184.02 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 32 | 10 | 235.80 | 2358.00 | 132.09 ms | 184.00 ms | 426.11 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 64 | 10 | 255.80 | 2558.00 | 233.88 ms | 350.64 ms | 815.10 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 1 | 50 | 6.60 | 330.00 | 152.55 ms | 160.86 ms | 174.49 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 8 | 50 | 42.20 | 2110.00 | 191.66 ms | 203.57 ms | 208.36 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 16 | 50 | 71.40 | 3570.00 | 225.30 ms | 243.52 ms | 266.47 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 32 | 50 | 104.10 | 5205.00 | 311.50 ms | 344.11 ms | 367.86 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Hot Chocolate + EF Core | 64 | 50 | 121.10 | 6055.00 | 524.17 ms | 684.62 ms | 731.16 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |

## Workloads

**MutationWholeGraph** creates one Customer, one CustomerBankingRelationship, one Contract and two Transactions in one GraphQL mutation. The child foreign keys are resolved from the parent operation results by Foundgine.

**QueryTop50** selects the first 50 customers and traverses Customer -> CustomerBankingRelationship -> Contract -> Transaction.

The Foundgine warm cache applies to the provider execution plan for the read/query workload. Mutation plans are compiled per request because their parameter values are intentionally dynamic.

Each warm-up and measurement phase has a hard wall-clock boundary. At phase expiry, new requests stop immediately and in-flight HTTP requests are cancelled. Cancelled requests at the phase boundary are not counted as errors or measured samples.

Requests that exceed the explicit request timeout are counted as timeouts. The benchmark no longer uses a 30-second HttpClient timeout to drain a phase.
