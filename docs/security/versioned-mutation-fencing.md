# Versioned mutation commit fencing

Foundgine versioned mutation leases expose a helper that places the selected semantic version and its lifecycle fencing epoch into the execution context. The caller must use the context returned by the lease when invoking the mutation engine.

## C#

```csharp
using var lease = mutationCatalog.Acquire("v2");
var executionContext = lease.CreateExecutionContext(requestContext);
var result = await lease.Engine.ExecuteAsync(request, executionContext, cancellationToken);
```

## Java

```java
try (var lease = mutationCatalog.acquire("v2")) {
    var executionContext = lease.createExecutionContext(requestContext);
    var result = lease.engine().executeAsync(request, executionContext, cancellationToken);
}
```

The context carries two reserved engine-owned values:

- `foundgine.version.fence.version`
- `foundgine.version.fence.epoch`
- `foundgine.version.fence.lease-id`

Do not construct or override these values manually. `CreateExecutionContext` / `createExecutionContext` renews the specific distributed lease before issuing the context, rejects a lost lease, and requires a positive fencing epoch. The lease ID is checked against the durable lease row at the mutation boundary; this prevents a previously issued context from remaining valid after its lease expires. A local-only runtime catalog does not issue a commit-fencing token.

## PostgreSQL provider guarantee

The PostgreSQL batched SQL provider, EF Core provider, and JPA provider recognize a version-fenced context and, in the same database transaction as the mutation, execute a `SELECT ... FOR SHARE` against `foundgine_version_lifecycle`. Each requires the lifecycle row to be `ACTIVE` with the supplied `fencing_epoch`, then locks the specific lease row and verifies the lease ID, epoch, and `expires_at > clock_timestamp()`. Both row locks are held until the mutation transaction commits or rolls back.

The lifecycle coordinator changes the lifecycle row when retirement begins and locks that row before mutating lease records. Mutation providers take shared locks in the same order (lifecycle row, then lease row), preventing lock-order inversion. PostgreSQL row locking therefore serializes both lease expiry/release and retirement races:

- If the mutation obtains the shared row lock first, retirement waits for the mutation transaction to finish.
- If retirement changes the row first, the mutation sees a non-active state or a different epoch and fails closed.

The C# batched SQL provider requires a caller-owned transaction on the same connection. The C# EF Core provider validates through the active `DbContext` transaction and currently requires the Npgsql EF Core provider. The Java batched SQL provider and JPA provider validate through their active JDBC/JPA transaction; the JPA source uses a resource-local `EntityTransaction`. All paths retain the PostgreSQL row lock through commit/rollback.

## Explicit limitations

- The PostgreSQL batched SQL path is fenced. A version-fenced request that needs the sequential SQL fallback is rejected rather than executed without the same guarantee.
- This database-row-lock mechanism requires the PostgreSQL lifecycle coordinator and mutation provider to use the same writable PostgreSQL database and lifecycle table. A Redis-only lifecycle coordinator does not automatically establish a PostgreSQL commit fence.
- Other mutation providers must implement an equivalent atomic commit-boundary fence before they can claim versioned mutation fencing.
- Callers using a versioned mutation catalog must use the lease-produced execution context. Calling `Get` / `get` or passing an ordinary context does not carry a fencing token.

This is a provider-specific guarantee, not a claim that all Foundgine mutation providers are fenced. Keep unsupported combinations fail-closed until their transaction semantics are implemented and covered by provider conformance tests.


## Fail-closed provider coverage

The generic sequential SQL mutation provider and ORM sources without a transaction-bound validator reject any context containing a version-fence value. They do not attempt a best-effort check outside the mutation transaction. This prevents a versioned mutation from silently bypassing the PostgreSQL transaction-lock guarantee.

The currently supported commit-boundary paths are PostgreSQL batched SQL, EF Core on Npgsql, and JPA on PostgreSQL. The following paths remain intentionally unavailable for version-fenced requests until they implement and test an equivalent validator held through commit:

- Generic sequential SQL execution.
- Any provider whose lifecycle coordinator and write transaction do not share the same authoritative fencing record.

The EF Core and JPA integrations now validate after opening/joining the ORM transaction and before the first flush/write, using the same connection and transaction that will commit the mutation. They retain the lifecycle row lock until commit/rollback. Merely checking the coordinator before opening the ORM transaction is not sufficient.

## Shared PostgreSQL mutation ledger and recovery

`PostgresMutationExecutionLedger` is the cluster-shared implementation of `IMutationExecutionLedger` in both SDKs. Apply its schema with `PostgresMutationExecutionLedgerMigrator` before enabling mutation execution. The ledger stores the canonical, payload-free `foundgine-mutation-ledger-v1` record JSON alongside indexed state, request ID, optimistic version, start time, and audit acknowledgement columns. `tryCreate` is protected by a unique identity key; `tryUpdate` is compare-and-set on the record version. `listUnresolved` returns `STARTED`, `IN_DOUBT`, and committed records with an unacknowledged audit event, oldest first. Database errors fail closed; the mutation engine must not dispatch when it cannot durably write the initial `STARTED` record.

Recovery is deliberately separate from version admission. A recovery worker can inspect and reconcile an old version's `IN_DOUBT` record while that version is `RETIRING` or `RETIRED`; it must use the original version's provider/reconciler and retain those dependencies until records are terminal. Reconciliation is observational and must never blindly re-dispatch the mutation. A `NOT_APPLIED` verdict is safe only when the provider can prove the original operation cannot still commit; otherwise the record remains unresolved.

**Version-scoped identity:** new records created by a versioned mutation engine carry both `semanticVersion` and `contractFingerprint`. The canonical ledger identity is a length-prefixed encoding of `(tenant, subject, semanticVersion, contractFingerprint, idempotencyKey)`, so the same caller key can identify independent records in different releases or contract revisions without delimiter ambiguity. The PostgreSQL provider hashes this complete identity for its unique key; in-memory and file ledgers use the same canonical identity. Unversioned records retain the original identity encoding so existing persisted PostgreSQL rows and v1 JSONL journals remain addressable. The canonical JSON format adds the two optional fields only for version-scoped records; old journal lines continue to round-trip byte-for-byte.

The scoped lookup API is available in both SDKs, and recovery sweep uses the scope stored on each record. Legacy lookup methods address only unversioned records; custom ledger implementations that do not implement scoped lookup fail closed for versioned recovery. `requestId` remains globally unique in the PostgreSQL table, independent of semantic scope.
