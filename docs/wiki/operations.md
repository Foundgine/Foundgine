# Operations, configuration, diagnostics and testing

## Configuration

Foundgine options configure model registration, providers, capabilities, retrieval budgets, security integrations, gateway behavior, event delivery, and diagnostics. Keep configuration explicit and validate it at startup. Secrets such as signing keys, passphrases, database credentials, and service tokens belong in a secret manager or protected environment configuration, never in source control.

## Resource governance

Treat limits as part of the security model. Bound request size, candidate count, alias/token count, graph/path exploration, retrieval time, query execution, result count, mutation batch size, and workflow activity duration. A limit being reached should produce a clear bounded outcome, not an unbounded retry or unsafe fallback.

## Diagnostics and audit

Use structured diagnostics with correlation identifiers. Distinguish operational telemetry (latency, counts, errors) from security audit evidence (principal, decision, scope, plan identity, approval, execution outcome). Avoid putting secrets, raw warrants, tokens, or sensitive values into logs.

## Testing layers

- Unit tests: validators, semantic rules, planners, canonicalization, and individual components.
- Provider conformance tests: same semantic behavior across provider implementations.
- Integration tests: real databases, identity providers, event stores, workflow engines, and transports.
- End-to-end tests: caller-to-execution flows with authorization and evidence.
- Security tests: tenant isolation, replay, warrant tampering, approval binding, privilege escalation, prompt/tool injection, and fail-closed behavior.
- AOT tests: generated metadata, trimming, publish, and runtime consumption.

## Release verification

Build and test the C# and Java implementations independently. Verify NuGet and Maven package contents, analyzer/processor assets, dependency versions, signing, and consumer restore/compile. A static configuration check is not equivalent to a successful build or integration test.

## Result cache across replicas: what was measured

The CoffeeBeanery scale-out experiment (3 December 2026) compared a process-local result cache with a Redis-shared one on 1, 2, 4 and 8 replicas behind a round-robin load balancer, on one machine, with a read-only repeated-query workload. Results in short:

- **Throughput:** the shared cache was faster in 5 of 40 local/shared pairs (all at concurrency 32, batch 1 or 10, ratios 1.01 to 1.25) and slower in 35. The median shared-to-local ratio was 0.67, and all 20 pairs at concurrency 128 were slower with the shared cache.
- **Tail latency:** at concurrency 32 with batch 1 or 10 the shared cache had the lower p99 in all 8 cells.
- **Hit rate:** both modes were at or near 100% in almost every cell, so there was no hit-rate gap for the shared cache to close. Larger pools, TTL expiry, eviction and mutations were not tested.
- **Scaling:** throughput did not scale cleanly in either mode on this host (at batch 1 it peaked at 4 replicas), and the cause is not established.

- **Consistency (design property, not measured):** with the shared cache all replicas see one cache and an invalidation reaches all of them before the mutation returns, so they stay in sync. Local caches are separate per replica and are not in sync: a write clears only the replica that served it unless `PropagatingResultCache` and a broker are configured, and the others converge when the event arrives or when the TTL expires. The benchmark ran no mutations, so this comes from the implementation and its documentation, not from the run.

How to use this: the set gives no evidence that a shared cache raises throughput for a read-only workload whose key set fits in each replica. It also does not test what a shared cache is for: read-after-write consistency across replicas (a local cache is cleared only on the replica that served the write, and the others converge by TTL or an invalidation event), a cache larger than one process, and a new replica finding a warm cache. Choose between the two on those requirements and measure your own workload. Each cell was one window and one repeat on a shared host, and the numbers were re-entered from a console summary; see the [full write-up and limits](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/benchmarks/CoffeeBeanery.Performance/README.md) and the [public evidence page](https://foundgine.io/performance/#coffeebeanery-scale-out).

## Adding a capability

1. State the user-visible capability and its security boundary.
2. Identify the smallest stable core contract.
3. Implement orchestration in runtime only when it is cross-provider behavior.
4. Put vendor-specific behavior in providers/extensions.
5. Add startup validation and bounded resource controls.
6. Add positive, negative, and provider conformance tests.
7. Add a sample and update this wiki plus the public API reference.

## Where to look

- C# tests: `src/csharp/tests`, `src/csharp/security`, `src/csharp/benchmarks`.
- Java tests and samples: modules under `src/java`, `src/java/samples`, and `src/java/security`.
- Existing guides: [Testing](../TESTING.md), [Source coverage](../SOURCE-COVERAGE.md), and the automated workflows in [`.github/workflows/`](https://github.com/Foundgine/Foundgine/blob/main/.github/workflows).

See also: [Insights, evidence and auditing](insights-evidence-auditing.md), [ORM providers](orm-providers.md), [Extensions](extensions.md).
