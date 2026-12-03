# CoffeeBeanery / Three API Performance Benchmark

- Generated: `2026-12-02T08:23:00.5022637+00:00`
- Warm-up: `3s`
- Measurement: `10s`
- Request timeout: `5s`
- Readiness timeout: `120s`
- Drain timeout: `30s`
- Concurrency: `1, 8, 16, 32, 64`

## Results

| Operation | Target | Concurrency | Batch | RPS | Logical/s | p50 | p95 | p99 | CPU avg/max | MEM avg/max/end | Errors |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Query top 50 graph | Foundgine - no cache | 1 | 1 | 357.90 | 357.90 | 2.47 ms | 4.16 ms | 5.47 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - no cache | 8 | 1 | 2089.60 | 2089.60 | 3.56 ms | 5.97 ms | 7.91 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - no cache | 16 | 1 | 2146.30 | 2146.30 | 6.83 ms | 13.08 ms | 16.99 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - no cache | 32 | 1 | 2613.90 | 2613.90 | 11.61 ms | 21.01 ms | 26.27 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Query top 50 graph | Foundgine - no cache | 64 | 1 | 2665.70 | 2665.70 | 22.46 ms | 42.27 ms | 53.98 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 1 | 1 | 269.70 | 269.70 | 3.57 ms | 4.38 ms | 4.87 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 8 | 1 | 817.40 | 817.40 | 10.17 ms | 12.83 ms | 14.65 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 16 | 1 | 819.70 | 819.70 | 20.53 ms | 25.05 ms | 27.94 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 32 | 1 | 784.50 | 784.50 | 39.87 ms | 57.85 ms | 75.35 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 64 | 1 | 834.30 | 834.30 | 76.48 ms | 93.06 ms | 109.06 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 1 | 10 | 22.40 | 224.00 | 44.12 ms | 47.80 ms | 48.86 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 8 | 10 | 177.80 | 1778.00 | 44.23 ms | 48.88 ms | 50.69 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 16 | 10 | 350.10 | 3501.00 | 45.30 ms | 50.34 ms | 52.86 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 32 | 10 | 595.80 | 5958.00 | 52.24 ms | 66.67 ms | 85.39 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 64 | 10 | 588.80 | 5888.00 | 105.97 ms | 140.20 ms | 175.50 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 1 | 50 | 21.00 | 1050.00 | 47.32 ms | 51.06 ms | 51.70 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 8 | 50 | 169.80 | 8490.00 | 46.91 ms | 52.42 ms | 56.39 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 16 | 50 | 282.30 | 14115.00 | 56.20 ms | 63.53 ms | 74.64 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 32 | 50 | 280.80 | 14040.00 | 112.91 ms | 134.65 ms | 148.04 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Mutation whole graph | Foundgine - no cache | 64 | 50 | 277.00 | 13850.00 | 223.95 ms | 260.93 ms | 299.09 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 1 | 1 | 149.10 | 149.10 | 6.51 ms | 7.97 ms | 8.87 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 8 | 1 | 588.20 | 588.20 | 12.38 ms | 21.36 ms | 34.69 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 16 | 1 | 701.00 | 701.00 | 23.24 ms | 28.46 ms | 32.14 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 32 | 1 | 725.00 | 725.00 | 44.80 ms | 54.02 ms | 60.46 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 64 | 1 | 710.20 | 710.20 | 87.93 ms | 119.65 ms | 139.32 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 1 | 10 | 20.70 | 207.00 | 47.92 ms | 51.46 ms | 51.96 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 8 | 10 | 165.20 | 1652.00 | 48.11 ms | 53.43 ms | 56.41 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 16 | 10 | 327.10 | 3271.00 | 48.50 ms | 54.80 ms | 58.87 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 32 | 10 | 465.30 | 4653.00 | 68.49 ms | 87.24 ms | 93.71 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 64 | 10 | 523.20 | 5232.00 | 119.33 ms | 165.41 ms | 178.28 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 1 | 50 | 19.80 | 990.00 | 50.53 ms | 54.27 ms | 55.18 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 8 | 50 | 159.00 | 7950.00 | 50.20 ms | 55.96 ms | 60.16 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 16 | 50 | 247.30 | 12365.00 | 63.17 ms | 79.97 ms | 110.33 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 32 | 50 | 232.80 | 11640.00 | 133.17 ms | 196.10 ms | 236.44 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |
| Upsert + select (upsert then query top 50 full graph) | Foundgine - no cache | 64 | 50 | 261.70 | 13085.00 | 241.47 ms | 334.21 ms | 376.72 ms | 0.00/0.00% | 0.00/0.00/0.00 MB | 0 |

## Workloads

**MutationWholeGraph** creates one Customer, one CustomerBankingRelationship, one Contract and two Transactions in one GraphQL mutation. The child foreign keys are resolved from the parent operation results by Foundgine.

**QueryTop50** selects the first 50 customers and traverses Customer -> CustomerBankingRelationship -> Contract -> Transaction.

The Foundgine warm cache applies to the provider execution plan for the read/query workload. Mutation plans are compiled per request because their parameter values are intentionally dynamic.

Each warm-up and measurement phase has a hard wall-clock boundary. At phase expiry, new requests stop immediately and in-flight HTTP requests are cancelled. Cancelled requests at the phase boundary are not counted as errors or measured samples.

Requests that exceed the explicit request timeout are counted as timeouts. The benchmark no longer uses a 30-second HttpClient timeout to drain a phase.
