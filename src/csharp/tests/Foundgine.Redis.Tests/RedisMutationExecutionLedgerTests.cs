using Foundgine.Core.Execution;
using Foundgine.Providers.Redis;
using Foundgine.Runtime.Recovery;
using Xunit;
using Xunit.Sdk;

namespace Foundgine.Redis.Tests;

/// <summary>
/// The Redis mutation ledger and recovery-lease store against a real Redis-protocol server. Port of the Java
/// <c>RedisMutationExecutionLedgerTest</c>, which runs the same Lua scripts. Set FOUNDGINE_REDIS to host:port.
/// </summary>
public sealed class RedisMutationExecutionLedgerTests
{
    private static RespRedis Server() => RespRedis.FromEnvironment() ?? throw SkipException.ForSkip("Set FOUNDGINE_REDIS to run live Redis integration tests.");
    private static RedisMutationExecutionLedger Ledger(RespRedis server, string prefix) => new(server, prefix);
    private static string Prefix() => $"{{fgtest:{Guid.NewGuid():N}}}:";
    private static string NewKey() => "rl-" + Guid.NewGuid().ToString("N");

    private static MutationExecutionRecord Started(string key, DateTimeOffset startedAt)
    {
        var requestId = "req-" + Guid.NewGuid().ToString("N");
        var receipt = new ExecutionReceipt(requestId, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
            startedAt, startedAt, [1], ["write"], "pending", CorrelationId: "corr-" + key);
        return new MutationExecutionRecord("t", "s", key, requestId, "plan", "corr-" + key, MutationExecutionState.Started, 1, 0,
            startedAt, startedAt, startedAt.AddSeconds(60), receipt, [], false, null);
    }

    private static MutationExecutionRecord Abandoned(string key) => Started(key, DateTimeOffset.UtcNow.AddSeconds(-120));

    private static MutationExecutionRecord To(MutationExecutionRecord r, MutationExecutionState state, bool audit)
    {
        var next = r.Transition(state, DateTimeOffset.UtcNow, r.Receipt, r.AffectedRows, "test");
        return audit ? next.WithAuditAcknowledged(DateTimeOffset.UtcNow) : next;
    }

    [RedisFact]
    public async Task Exactly_one_of_many_concurrent_creators_wins()
    {
        var server = Server();
        var prefix = Prefix();
        var key = NewKey();
        var results = await Task.WhenAll(Enumerable.Range(0, 16)
            .Select(_ => Task.Run(async () => (await Ledger(server, prefix).TryCreateAsync(Abandoned(key))).Created)));
        Assert.Equal(1, results.Count(created => created));
        Assert.Single(await Ledger(server, prefix).ListUnresolvedAsync(100));
    }

    [RedisFact]
    public async Task Create_returns_the_existing_record_and_compare_and_set_rejects_a_stale_writer()
    {
        var server = Server();
        var prefix = Prefix();
        var a = Ledger(server, prefix);
        var b = Ledger(server, prefix);
        var seed = Abandoned(NewKey());
        var first = await a.TryCreateAsync(seed);
        Assert.True(first.Created);
        Assert.Equal(1, first.Record.Version);
        var duplicate = await b.TryCreateAsync(Abandoned(seed.IdempotencyKey));
        Assert.False(duplicate.Created);
        Assert.Equal(seed.RequestId, duplicate.Record.RequestId);

        var moved = To(first.Record, MutationExecutionState.InDoubt, false);
        Assert.Equal(2, (await b.TryUpdateAsync(1, moved))!.Version);
        Assert.Null(await a.TryUpdateAsync(1, moved));
        Assert.Equal(2, (await a.FindAsync("t", "s", seed.IdempotencyKey))!.Version);
        Assert.Equal(MutationExecutionState.InDoubt, (await a.FindByRequestIdAsync(seed.RequestId))!.State);
        Assert.Null(await a.FindAsync("t", "s", "no-such-key"));
        Assert.Null(await a.FindByRequestIdAsync("no-such-request"));
    }

    [RedisFact]
    public async Task Unresolved_membership_follows_state_and_audit_and_is_oldest_first()
    {
        var server = Server();
        var l = Ledger(server, Prefix());
        var now = DateTimeOffset.UtcNow;
        var oldest = (await l.TryCreateAsync(Started(NewKey(), now.AddSeconds(-300)))).Record;
        var middle = (await l.TryCreateAsync(Started(NewKey(), now.AddSeconds(-200)))).Record;
        var newest = (await l.TryCreateAsync(Started(NewKey(), now.AddSeconds(-100)))).Record;
        Assert.Equal(new[] { oldest.RequestId, middle.RequestId, newest.RequestId },
            (await l.ListUnresolvedAsync(10)).Select(r => r.RequestId).ToArray());
        Assert.Equal(new[] { oldest.RequestId, middle.RequestId }, (await l.ListUnresolvedAsync(2)).Select(r => r.RequestId).ToArray());
        Assert.Empty(await l.ListUnresolvedAsync(0));

        Assert.NotNull(await l.TryUpdateAsync(1, To(oldest, MutationExecutionState.Aborted, false)));
        var committed = (await l.TryUpdateAsync(1, To(middle, MutationExecutionState.Committed, false)))!;
        Assert.Equal(new[] { middle.RequestId, newest.RequestId }, (await l.ListUnresolvedAsync(10)).Select(r => r.RequestId).ToArray());
        Assert.NotNull(await l.TryUpdateAsync(committed.Version, committed.WithAuditAcknowledged(DateTimeOffset.UtcNow)));
        Assert.Equal(new[] { newest.RequestId }, (await l.ListUnresolvedAsync(10)).Select(r => r.RequestId).ToArray());
    }

    [RedisFact]
    public async Task Reopening_an_aborted_attempt_moves_the_request_index()
    {
        var l = Ledger(Server(), Prefix());
        var created = (await l.TryCreateAsync(Abandoned(NewKey()))).Record;
        var aborted = (await l.TryUpdateAsync(1, To(created, MutationExecutionState.Aborted, false)))!;
        var newRequest = "req-" + Guid.NewGuid().ToString("N");
        var reopened = aborted.Reopen(newRequest, "corr-2", DateTimeOffset.UtcNow, DateTimeOffset.UtcNow.AddSeconds(60), aborted.Receipt);
        Assert.NotNull(await l.TryUpdateAsync(aborted.Version, reopened));
        Assert.Null(await l.FindByRequestIdAsync(created.RequestId));
        Assert.Equal(MutationExecutionState.Started, (await l.FindByRequestIdAsync(newRequest))!.State);
    }

    [RedisFact]
    public async Task Recovery_lease_is_exclusive_and_fences_a_superseded_worker()
    {
        var server = Server();
        var prefix = Prefix();
        var a = Ledger(server, prefix);
        var b = Ledger(server, prefix);
        var created = (await a.TryCreateAsync(Abandoned(NewKey()))).Record;
        var id = created.RequestId;
        var first = (await a.TryAcquireRecoveryLeaseAsync(id, "replica-a", TimeSpan.FromMinutes(1)))!;
        Assert.Equal(1, first.Epoch);
        Assert.Null(await b.TryAcquireRecoveryLeaseAsync(id, "replica-b", TimeSpan.FromMinutes(1)));
        await a.ReleaseRecoveryLeaseAsync(first);
        var second = (await b.TryAcquireRecoveryLeaseAsync(id, "replica-b", TimeSpan.FromMinutes(1)))!;
        Assert.Equal(2, second.Epoch);

        var next = To(created, MutationExecutionState.InDoubt, false);
        Assert.Null(await a.TryUpdateWithRecoveryLeaseAsync(1, next, first));
        Assert.Equal(1, (await a.FindAsync("t", "s", created.IdempotencyKey))!.Version);
        Assert.NotNull(await b.TryUpdateWithRecoveryLeaseAsync(1, next, second));
        Assert.Null(await a.TryRenewRecoveryLeaseAsync(first, TimeSpan.FromMinutes(1)));
    }

    [RedisFact]
    public async Task The_fence_checks_the_epoch_on_its_own_when_the_same_owner_reacquires()
    {
        var l = Ledger(Server(), Prefix());
        var created = (await l.TryCreateAsync(Abandoned(NewKey()))).Record;
        var old = (await l.TryAcquireRecoveryLeaseAsync(created.RequestId, "replica-a", TimeSpan.FromMilliseconds(150)))!;
        await Task.Delay(350);
        var current = (await l.TryAcquireRecoveryLeaseAsync(created.RequestId, "replica-a", TimeSpan.FromMinutes(1)))!;
        Assert.Equal(2, current.Epoch);
        var next = To(created, MutationExecutionState.InDoubt, false);
        Assert.Null(await l.TryUpdateWithRecoveryLeaseAsync(1, next, old));
        Assert.Null(await l.TryRenewRecoveryLeaseAsync(old, TimeSpan.FromMinutes(1)));
        Assert.NotNull(await l.TryUpdateWithRecoveryLeaseAsync(1, next, current));
    }

    [RedisFact]
    public async Task An_expired_lease_cannot_renew_or_settle_but_can_be_taken_over_with_a_higher_epoch()
    {
        var l = Ledger(Server(), Prefix());
        var created = (await l.TryCreateAsync(Abandoned(NewKey()))).Record;
        var first = (await l.TryAcquireRecoveryLeaseAsync(created.RequestId, "replica-a", TimeSpan.FromMilliseconds(200)))!;
        Assert.NotNull(await l.TryRenewRecoveryLeaseAsync(first, TimeSpan.FromMilliseconds(200)));
        await Task.Delay(450);
        Assert.Null(await l.TryRenewRecoveryLeaseAsync(first, TimeSpan.FromMinutes(1)));
        Assert.Null(await l.TryUpdateWithRecoveryLeaseAsync(1, To(created, MutationExecutionState.Aborted, false), first));
        var takeover = (await l.TryAcquireRecoveryLeaseAsync(created.RequestId, "replica-b", TimeSpan.FromMinutes(1)))!;
        Assert.Equal(2, takeover.Epoch);
    }

    [RedisFact]
    public async Task A_lease_on_a_superseded_attempt_cannot_overwrite_the_reopened_record()
    {
        var l = Ledger(Server(), Prefix());
        var created = (await l.TryCreateAsync(Abandoned(NewKey()))).Record;
        var staleLease = (await l.TryAcquireRecoveryLeaseAsync(created.RequestId, "replica-a", TimeSpan.FromMinutes(1)))!;
        var aborted = (await l.TryUpdateAsync(1, To(created, MutationExecutionState.Aborted, false)))!;
        var newRequest = "req-" + Guid.NewGuid().ToString("N");
        var reopened = (await l.TryUpdateAsync(aborted.Version,
            aborted.Reopen(newRequest, "corr-2", DateTimeOffset.UtcNow, DateTimeOffset.UtcNow.AddSeconds(60), aborted.Receipt)))!;
        var stale = To(created, MutationExecutionState.Committed, true);
        Assert.Null(await l.TryUpdateWithRecoveryLeaseAsync(reopened.Version, stale, staleLease));
        var stored = (await l.FindAsync("t", "s", created.IdempotencyKey))!;
        Assert.Equal(newRequest, stored.RequestId);
        Assert.Equal(MutationExecutionState.Started, stored.State);
    }

    [Fact]
    public async Task An_unreachable_server_fails_closed_with_a_ledger_exception()
    {
        var l = new RedisMutationExecutionLedger(new DownBackend());
        await Assert.ThrowsAsync<MutationLedgerException>(async () => await l.TryCreateAsync(Abandoned(NewKey())));
        await Assert.ThrowsAsync<MutationLedgerException>(async () => await l.FindAsync("t", "s", "k"));
        await Assert.ThrowsAsync<MutationLedgerException>(async () => await l.ListUnresolvedAsync(5));
        await Assert.ThrowsAsync<MutationLedgerException>(async () => await l.TryAcquireRecoveryLeaseAsync("r", "o", TimeSpan.FromSeconds(1)));
    }

    [Fact]
    public async Task Validates_prefix_and_duration()
    {
        Assert.Throws<ArgumentException>(() => new RedisMutationExecutionLedger(new DownBackend(), " "));
        Assert.Throws<ArgumentException>(() => new RedisMutationExecutionLedger(new DownBackend(), "has space"));
        var l = new RedisMutationExecutionLedger(new DownBackend());
        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(async () => await l.TryAcquireRecoveryLeaseAsync("r", "o", TimeSpan.Zero));
    }

    private sealed class DownBackend : IRedisScriptBackend
    {
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
            => throw new IOException("connection refused");
    }
}
