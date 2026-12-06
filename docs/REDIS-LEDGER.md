# Redis mutation ledger and recovery leases

`RedisMutationExecutionLedger` (C# `Foundgine.Providers.Redis`, Java `com.foundgine.providers.recovery.redis`) implements
`IMutationExecutionLedger` and `IMutationRecoveryLeaseStore` on a Redis-protocol server. It is the second shared ledger next to
`PostgresMutationExecutionLedger` and gives the same contract: write-ahead intent before dispatch, version compare-and-set,
oldest-first `listUnresolved`, and exclusive, fenced recovery ownership. The recovery worker, heartbeat and `MutationRecovery`
use it unchanged.

## Read this before choosing it over PostgreSQL

A ledger record is the durable intent for a mutation, and a lease epoch is a fencing token. Both are only as durable as the
Redis deployment. If the server acknowledges a write and then loses it, the guarantees fail:

- **Asynchronous replication and failover.** A promoted replica can be missing the latest records and the latest lease epoch.
  A mutation can then be dispatched twice, and an owner whose epoch was lost can pass the fence.
- **Restart without persistence.** With no append-only file, a restart empties the ledger.

Run it on a single primary with AOF `appendfsync always`, and do not fail over to an asynchronous replica without accepting
that window. Where a lost ledger write means a duplicated payment or similar, use PostgreSQL. The tests below prove the
protocol (atomicity, fencing, expiry on the server clock); they cannot prove your deployment's durability.

## How it works

Every operation is one Lua script, so each is atomic on the server. Lease expiry is judged by the server's `TIME`, never by a
replica's clock. The settling update checks, in the same script, the record version, that the lease belongs to the record's
current request id, and the lease's owner, epoch and expiry.

| Key | Holds |
| --- | --- |
| `<prefix>rec:<sha256 of identity>` | hash: `version`, `state`, `started` (ms), `audit`, `request_id`, `json` (the `foundgine-mutation-ledger-v1` record) |
| `<prefix>req:<request id>` | the identity hash, for `findByRequestId` |
| `<prefix>unresolved` | sorted set of identity hashes by start time: `STARTED`, `IN_DOUBT`, and `COMMITTED` with an unacknowledged audit event |
| `<prefix>lease:<request id>` | hash: `owner`, `epoch`, `expires` (ms, server clock) |

The identity hash is the same SHA-256 the PostgreSQL ledger uses, and the key layout and scripts are byte-identical in both
SDKs, so Java and .NET replicas can share one server.

```java
var ledger = new RedisMutationExecutionLedger(new LettuceScriptBackend(commands));   // Java
```
```csharp
var ledger = new RedisMutationExecutionLedger(new StackExchangeScriptBackend(connection));   // C#
```

Pass the ledger to the mutation engine and to `MutationRecovery` like any other ledger. Both SDKs reuse the script backend
the MCP session store and result cache already use, so no new client dependency is needed.

## Behaviour you should know

- **Cluster.** The default prefix `{foundgine:mutation-ledger}:` carries a hash tag, so every key lands in one slot and the
  scripts are valid on Redis Cluster. One slot is fine for metadata of this size. A custom prefix must keep its own `{tag}`.
  The update and lookup scripts build the other keys from the prefix inside the script, which is valid only because of that tag.
- **Fail closed.** An unreachable server or an error reply surfaces as `MutationLedgerException`, so the engine does not
  dispatch. A failed lease renewal is handled by the heartbeat exactly as with PostgreSQL.
- **Releasing a lease keeps its epoch.** Lease hashes are never deleted, so an epoch cannot restart from 1 and let a stale owner
  match again. They are small; remove the ones for old requests yourself.
- **Ordering.** `listUnresolved` orders by start time to the millisecond (PostgreSQL keeps microseconds); records that start in
  the same millisecond come back in identity-hash order.
- **Servers.** Tested on Redis 7.0.15. Scripts use `TIME`, `HINCRBY`, multi-field `HSET` and sorted sets, and call
  `redis.replicate_commands()` only where it exists, so Redis 5+ and current Valkey should work. Valkey and Microsoft Garnet
  were not tested.

## Tests

- Java `RedisMutationExecutionLedgerTest` (13) and `RedisMutationRecoveryOwnershipTest` (7), C# `RedisMutationExecutionLedgerTests`
  (10). Set `FOUNDGINE_REDIS=host:port`; each test uses its own key prefix and deletes nothing. The ownership tests cover the
  same scenarios as the PostgreSQL ones: the heartbeat keeping one epoch through a call 2.7x the lease, a lease taken over or
  expired on the server, two replicas never reconciling one record at once, an outage mid-reconciliation, a replica dying with
  its lease, and four replicas with a flaky provider settling 30 records with exactly one fenced settling update each.
- Every clause of the settling fence is pinned by its own test (owner, epoch, expiry, request match): removing any one of them
  from the script makes a test fail.
- CI: `java-postgres-e2e` already sets `FOUNDGINE_REDIS`, runs these tests, and a following step fails if any was skipped.
