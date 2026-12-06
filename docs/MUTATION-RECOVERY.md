# Mutation recovery and distributed ownership

Foundgine records mutation intent before provider dispatch. A `STARTED` or `IN_DOUBT` record is reconciled from provider evidence; recovery must not blindly replay an unknown mutation.

## PostgreSQL multi-replica recovery

`PostgresMutationExecutionLedger` implements `IMutationRecoveryLeaseStore` in both C# and Java. `RedisMutationExecutionLedger` provides the same ledger and lease contract on a Redis-protocol server; read [REDIS-LEDGER.md](REDIS-LEDGER.md) for what it does and does not guarantee before choosing it. The migration creates `foundgine_mutation_recovery_lease`, keyed by the ledger request ID and linked to the durable mutation record.

- Acquisition is atomic across replicas and uses PostgreSQL `clock_timestamp()`.
- A lease has an owner ID, expiry, and monotonically increasing fencing epoch.
- Renewal is accepted only for the current owner/epoch while the lease is still live.
- Release expires the row but does not delete it, preserving the epoch for the next owner.
- Every recovery state transition and audit acknowledgement is a compare-and-set update that checks the owner, epoch, and unexpired lease in the same SQL statement as the ledger update.

A worker whose lease expires may finish an already-running provider reconciliation query, but its result cannot settle the ledger after another worker takes ownership. The next worker must re-read the ledger and reconcile again. Unknown provider outcomes remain `IN_DOUBT`.

## Recovery with version-scoped mutations

When model registrations carry their own mutation schema and provider, no host-level `IFoundgineMutations` exists. A recovery worker is still needed, and it must not ask one version's provider about another version's mutation (a provider that never saw the write answers "not applied", the execution is aborted and the key can be retried although the mutation was applied).

- C#: `AddFoundgineMutationRecoveryWorker()` detects version-scoped mutations and builds the worker over `FoundgineVersionedMutationRecoveryRouter`. Java: `new FoundgineVersionedMutationRecoveryRouter(catalog, models).worker(options)`, then `start()`.
- Every unresolved record carries the semantic version and contract fingerprint of the engine that wrote it. The router reconciles a record only through the engine of that version, while holding the version's lifecycle lease, and only if the version is registered, ACTIVE, and its current contract fingerprint equals the recorded one.
- Anything else is **not reconciled**: it is counted as `Unroutable` (worker status and pass result), deferred with backoff, and stays unresolved in the ledger. That covers a retired version, an unregistered label, a model whose contract changed under the same label, and records written without a version. Resolve those by re-activating the version or with the operator override.
- All versions share the ledger configured on the host (`MutationLedger` or the registered `IMutationExecutionLedger`), so one worker lists every version's records.
- Retiring a version does not wait for its unresolved executions: watch `Unroutable` before retiring.

## Scope and limitations

- The PostgreSQL implementation provides cross-replica ownership only when all workers use the same PostgreSQL ledger database.
- In-memory and file ledgers retain the compatibility path for single-process/test use; they do not provide cluster-wide exclusion.
- Manual operator resolution still uses the ledger's optimistic compare-and-set and is not represented as an automated recovery lease owner.
- The worker renews immediately before each state/audit update. There is not yet a periodic heartbeat during a long provider reconciliation call. If that call exceeds the lease duration, the old worker cannot settle its result and another worker must retry.
- The provider reconciler must be observational/idempotent. A recovery lease protects ledger settlement; it does not make an arbitrary external reconciliation side effect safe.

Run the C# PostgreSQL Testcontainers integration suite and the Java provider integration tests against PostgreSQL to verify exclusive acquisition, epoch takeover, stale-worker rejection, and recovery after process loss. Full .NET 10 and Java 27/Maven CI remains required before production release.
