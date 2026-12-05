# Run 5 — High-Assurance TransferFunds: EF Core vs Foundgine, fastest path each

Run 5 reuses the Run 4 execution harness shape: fresh PostgreSQL per fixture tier, deterministic fixture seeding, warmups, repeated concurrent batches, latency percentiles, RPS, Docker lifecycle, per-run JSON metadata, and `publish-report.ps1` through the shared report publisher.

## What this benchmark is actually comparing

This is intentionally a **fixed endpoint vs dynamic endpoint** comparison, not a claim that the two sides have identical endpoint capabilities. EF Core exposes a pre-written single-transfer `transfer_funds` MCP tool. Foundgine exposes a dynamic semantic capability that can accept an array of transfer commands and lower them into one set-based PostgreSQL execution. The capability difference is the point of the benchmark: it measures whether a dynamic execution engine can batch logical work without requiring a separate hand-written batch endpoint for every operation.

## EF Core locking disclosure

EF Core does not expose a portable first-class `FOR UPDATE` row-lock API through its normal LINQ abstraction. The high-assurance EF benchmark was therefore explicitly modified to use PostgreSQL raw SQL `SELECT ... FOR UPDATE` reads in deterministic account order, plus the same transaction-scoped advisory idempotency lock used by the PostgreSQL implementation. EF Core still performs the tracked state transition and `SaveChangesAsync()`. The baseline should therefore be described as **EF Core + explicit PostgreSQL locking**, not vanilla out-of-the-box EF Core. This keeps the concurrency contract comparable rather than giving EF Core a weaker locking model.

## Compared implementations

Both sides are served over MCP so the comparison isolates the _execution/persistence stack_, not the transport. Each side is measured at **its own fastest available path** — this is not a single-transfer-vs-single-transfer comparison, it is best-vs-best.

- **MCP + EF Core Postgres** (`MCP.EfCore`, port `4411`) — the `transfer_funds` tool invokes `Foundgine.HighAssurance.EfCore.EfTransferFundsService` against the same `banking` schema and same domain `TransferFundsCommand`, authorization rule and invariants. It uses EF Core change tracking for the mutation while retaining the explicit advisory lock and raw `FOR UPDATE` locking reads. EF Core has no batch tool, so this is measured one transfer per MCP call — its fastest available path.
- **MCP + Foundgine Postgres, UNNEST batch** (`MCP.Foundgine`, port `4412`) — the `transfer_funds_batch` tool invokes `Foundgine.HighAssurance.Postgres.PostgresTransferFundsService` with an array of transfer commands per MCP call. Foundgine acquires transaction-scoped advisory locks for the batch, locks the union of involved accounts in deterministic order, validates the locked snapshot, and executes the state transition/idempotency/audit work in one PostgreSQL statement using `unnest(...)` over typed arrays. This is Foundgine's fastest available path, so it is what's compared — not the single-transfer `transfer_funds` tool.

The runner reports throughput as **operations/second** on both sides (EF Core: 1 op per MCP call; Foundgine: `RUN5_BATCH_SIZE` ops per MCP call, default `64`), and also reports an _amortized_ per-operation latency for the Foundgine batch (batch wall time ÷ batch size) alongside EF Core's true per-operation latency, since a raw batch-latency vs single-call-latency comparison would not be apples-to-apples.

## Default matrix

- customers/account pairs: `10,100,1000,10000`
- concurrency: `8,16,32,64`
- runs per tier: `30`
- warmups: `5`
- transfer amount: `1`
- actor: deterministic authorized owner
- tenant: `1`
- unique idempotency key per operation
- Foundgine batch size: `64` (`RUN5_BATCH_SIZE`)

## Run

```powershell
.\run-agent-benchmark.ps1 -CustomerCounts 10,100,1000,10000 -Concurrency 8,16,32,64 -Runs 30 -Warmups 5 -Publish
```

Reports are written under `artifacts/<tier>/concurrency-<n>/` and published using the same shared `publish-report-common.ps1` path used by Run 4.

## Published result snapshot — 10 customers / concurrency 64

The latest 30-run snapshot (5 December 2026 artifacts, batch size 8) reports:

| Metric                                |      MCP + EF Core | MCP + Foundgine UNNEST batch |
| ------------------------------------- | -----------------: | ---------------------------: |
| Average throughput                    |      1,163.2 ops/s |            **2,309.1 ops/s** |
| Throughput delta                      |                  — |      **+98.5% / 1.99×** |
| Average wall                          | 37.3 ms / transfer | 116.4 ms / 8-operation batch |
| Effective amortized operation latency |            37.3 ms |                  **~14.6 ms** |
| p50                                   |            37.4 ms |        99.8 ms / batch |
| p95                                   |           52.8 ms |        211.0 ms / batch |
| p99                                   |           55.2 ms |        220.4 ms / batch |
| Failed                                |        0 |                            0 |

These figures come from `docs-site/assets/agent-benchmark/run5-aggregate.json`. The earlier snapshot in this file (10.95×, batch size 64) no longer matches the published artifacts and was replaced. The Foundgine side of this run is the hand-written Npgsql `UNNEST` executor (`PostgresTransferFundsService`), not an EF Core or semantic-pipeline path, so it measures that executor and not the normal Foundgine pipeline.

The batch latency and single-transfer latency are deliberately kept separate: Foundgine's one MCP request carries 8 logical operations. The throughput comparison is the primary cross-model metric; the amortized latency is a derived per-operation view. This run is a throughput test, not a token-saving test: Foundgine carries more estimated context per operation here (see [Agent token economics](https://github.com/Foundgine/Foundgine/blob/main/docs/wiki/agent-token-economics.md)).

## Fixture data (seeded background)

Besides the deterministic transfer pairs (`run5:{i}:source` / `run5:{i}:destination`, which the runner uses and which are unchanged),
the seeder adds reproducible, heavy-tailed background data: accounts spread over owners and tenants (a heavy-tailed number of
accounts per owner), and a heavy-tailed number of past transfers per account, written as `transfer_idempotency` and `transfer_audit`
rows with consistent balances. Every table has at least `RUN5_MIN_ROWS` rows (default 1000), so the small tiers no longer run against
near-empty tables. The benchmark pairs are never touched by the background data.

* `RUN5_SEED` (default 20261202): same seed, same rows. `RUN5_SEED=0` restores the old fixture (pairs only, empty history).
* `RUN5_MIN_ROWS` (default 1000).
* `Run5SameClient` uses the same seeder. Not compiled yet, like the rest of checkpoint 5.
