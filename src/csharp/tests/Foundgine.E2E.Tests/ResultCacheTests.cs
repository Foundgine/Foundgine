using System.Security.Cryptography;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Security;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Runtime;
using Xunit;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Security.Warrants;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.E2E.Tests;

/// <summary>
/// The opt-in result cache must never weaken the pipeline: a handle is not a credential, a hit still requires a
/// freshly verified, unrevoked, single-use warrant and re-authorization, and foreign authorities are denied.
/// </summary>
public sealed class ResultCacheTests
{
    private const string Denied = "The result handle is invalid or has expired.";

    [Fact]
    public async Task Cache_is_off_by_default()
    {
        var provider = new CountingProvider();
        var engine = new FoundgineEngine(
            new FoundgineOptions { Model = Banking.BankingSemanticModel.Build(), AuthorizationPolicy = new AllowAllSemanticAuthorizationPolicy() },
            new TestCompiler(), provider);

        var first = await engine.ExecuteAsync(AnonymousRequest());
        await engine.ExecuteAsync(AnonymousRequest());

        Assert.Null(first.Cache);
        Assert.Equal(2, provider.ExecutionCount);
    }

    [Fact]
    public async Task Repeated_read_is_served_from_cache_and_returns_a_handle()
    {
        var f = new Fixture();
        var first = await f.Engine.ExecuteAsync(AnonymousRequest());
        var second = await f.Engine.ExecuteAsync(AnonymousRequest());

        Assert.Equal(1, f.Provider.ExecutionCount);
        Assert.False(first.Cache!.FromCache);
        Assert.True(second.Cache!.FromCache);
        Assert.Equal(first.Cache.Handle, second.Cache.Handle);
        Assert.Equal(first.Rows.Count, second.Rows.Count);
    }

    [Fact]
    public async Task Handle_is_opaque_and_leaks_no_schema_names()
    {
        var f = new Fixture();
        var handle = (await f.Engine.ExecuteAsync(AnonymousRequest())).Cache!.Handle;

        Assert.StartsWith("fgr1.", handle);
        Assert.DoesNotContain("Customer", handle);
        Assert.DoesNotContain("plan-v2", handle);
    }

    [Fact]
    public async Task Fetch_by_handle_serves_cached_rows()
    {
        var f = new Fixture();
        var handle = (await f.Engine.ExecuteAsync(AnonymousRequest())).Cache!.Handle;
        var viaHandle = await f.Engine.ExecuteByHandleAsync(handle, null);

        Assert.Equal(1, f.Provider.ExecutionCount);
        Assert.True(viaHandle.Cache!.FromCache);
    }

    [Fact]
    public async Task Unknown_handle_gets_generic_denial()
    {
        var f = new Fixture();
        var ex = await Assert.ThrowsAsync<UnauthorizedAccessException>(() =>
            f.Engine.ExecuteByHandleAsync("fgr1.AAAAAAAAAAAAAAAAAAAAAA", null));
        Assert.Equal(Denied, ex.Message);
    }

    [Fact]
    public async Task Anonymous_handle_cannot_be_used_by_a_warrant_holder()
    {
        using var f = new Fixture();
        var handle = (await f.Engine.ExecuteAsync(AnonymousRequest())).Cache!.Handle;
        var ex = await Assert.ThrowsAsync<UnauthorizedAccessException>(() =>
            f.Engine.ExecuteByHandleAsync(handle, f.Context("alice", "tenant-a", f.Warrant("alice", "tenant-a", "w-x", "n-x"))));
        Assert.Equal(Denied, ex.Message);
    }

    [Fact]
    public async Task Invalidation_forces_the_next_read_back_to_the_provider()
    {
        var f = new Fixture();
        await f.Engine.ExecuteAsync(AnonymousRequest());
        f.Cache.InvalidateAll();
        var after = await f.Engine.ExecuteAsync(AnonymousRequest());

        Assert.Equal(2, f.Provider.ExecutionCount);
        Assert.False(after.Cache!.FromCache);
    }

    [Fact]
    public void Store_after_invalidation_is_rejected_by_generation_check()
    {
        var cache = new MemoryResultCache();
        var observed = cache.Generation;
        cache.InvalidateAll();
        Assert.False(cache.TrySetResult("k", new ExecutionResult([]), TimeSpan.FromMinutes(1), observed));
        Assert.False(cache.TryGetResult("k", out _));
    }

    [Fact]
    public async Task Different_runtime_context_values_do_not_share_cached_rows()
    {
        var f = new Fixture();
        await f.Engine.ExecuteAsync(AnonymousRequest(), new ExecutionContext(new Dictionary<string, object?> { ["user.TenantId"] = 7 }));
        await f.Engine.ExecuteAsync(AnonymousRequest(), new ExecutionContext(new Dictionary<string, object?> { ["user.TenantId"] = 8 }));
        Assert.Equal(2, f.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Warrant_holder_reuses_cache_with_a_fresh_warrant_each_time()
    {
        using var f = new Fixture();
        var first = await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-1", "n-1"));
        var second = await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-2", "n-2"));
        var viaHandle = await f.Engine.ExecuteByHandleAsync(
            first.Cache!.Handle, f.Context("alice", "tenant-a", f.Warrant("alice", "tenant-a", "w-3", "n-3")));

        Assert.Equal(1, f.Provider.ExecutionCount);
        Assert.True(second.Cache!.FromCache);
        Assert.True(viaHandle.Cache!.FromCache);
    }

    [Fact]
    public async Task Replayed_warrant_is_rejected_even_when_the_rows_are_cached()
    {
        using var f = new Fixture();
        var first = await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-1", "n-1"));
        var replay = f.Context("alice", "tenant-a", f.Warrant("alice", "tenant-a", "w-1", "n-1"));

        await Assert.ThrowsAnyAsync<Exception>(() => f.Engine.ExecuteByHandleAsync(first.Cache!.Handle, replay));
        Assert.Equal(1, f.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Another_subject_with_a_valid_warrant_cannot_use_the_handle()
    {
        using var f = new Fixture();
        var handle = (await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-1", "n-1"))).Cache!.Handle;

        var ex = await Assert.ThrowsAsync<UnauthorizedAccessException>(() =>
            f.Engine.ExecuteByHandleAsync(handle, f.Context("mallory", "tenant-a", f.Warrant("mallory", "tenant-a", "w-m", "n-m"))));
        Assert.Equal(Denied, ex.Message);
        Assert.Equal(1, f.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Another_tenant_cannot_use_the_handle()
    {
        using var f = new Fixture();
        var handle = (await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-1", "n-1"))).Cache!.Handle;

        await Assert.ThrowsAnyAsync<Exception>(() =>
            f.Engine.ExecuteByHandleAsync(handle, f.Context("alice", "tenant-b", f.Warrant("alice", "tenant-a", "w-2", "n-2"))));
        Assert.Equal(1, f.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Revoked_warrant_is_denied_on_the_next_call_despite_cached_rows()
    {
        using var f = new Fixture();
        var first = await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-1", "n-1"));
        var next = f.Warrant("alice", "tenant-a", "w-2", "n-2");
        f.Revocations.Revoke(next, DateTimeOffset.UtcNow);

        await Assert.ThrowsAnyAsync<Exception>(() =>
            f.Engine.ExecuteByHandleAsync(first.Cache!.Handle, f.Context("alice", "tenant-a", next)));
        Assert.Equal(1, f.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Unauthenticated_probe_of_handles_learns_nothing()
    {
        using var f = new Fixture();
        var handle = (await f.Engine.ExecuteAsync(f.WarrantRequest("alice", "tenant-a", "w-1", "n-1"))).Cache!.Handle;
        var forged = f.Context("alice", "tenant-a", f.Warrant("alice", "tenant-a", "w-f", "n-f", f.OtherKey));

        var known = await Record.ExceptionAsync(() => f.Engine.ExecuteByHandleAsync(handle, forged));
        var unknown = await Record.ExceptionAsync(() => f.Engine.ExecuteByHandleAsync("fgr1.AAAAAAAAAAAAAAAAAAAAAA", forged));
        Assert.NotNull(known);
        Assert.Equal(known!.Message, unknown!.Message);
    }

    private static SemanticRequest AnonymousRequest() =>
        new(Banking.BankingSemanticModel.Customer, [new SemanticSelection(new FieldId(2), null, [])], null);

    private sealed class Fixture : IDisposable
    {
        public RSA Key { get; } = RSA.Create(2048);
        public RSA OtherKey { get; } = RSA.Create(2048);
        public CountingProvider Provider { get; } = new();
        public MemoryResultCache Cache { get; } = new();
        public MemorySecurityWarrantRevocationStore Revocations { get; } = new();
        public FoundgineEngine Engine { get; }

        public Fixture()
        {
            Engine = new FoundgineEngine(new FoundgineOptions
            {
                Model = Banking.BankingSemanticModel.Build(),
                AuthorizationPolicy = new AllowAllSemanticAuthorizationPolicy(),
                WarrantKeyResolver = new KeyResolver(Key),
                WarrantReplayStore = new MemorySecurityWarrantReplayStore(),
                WarrantRevocationStore = Revocations,
                ExpectedWarrantIssuer = "issuer",
                ResultCache = Cache
            }, new TestCompiler(), Provider);
        }

        public SemanticRequest WarrantRequest(string subject, string tenant, string id, string nonce) =>
            new(Banking.BankingSemanticModel.Customer, [new SemanticSelection(new FieldId(2), null, [])], null,
                Context(subject, tenant, Warrant(subject, tenant, id, nonce)));

        public SecurityExecutionContext Context(string subject, string tenant, SecurityWarrant warrant) =>
            new(warrant, subject, "api", tenant, tenant);

        public SecurityWarrant Warrant(string subject, string tenant, string id, string nonce, RSA? signer = null)
        {
            var grants = Engine.DescribeCapabilityContract().Capabilities
                .Where(c => c.Operation == "read").Select(c => new CapabilityGrant(c.Id, "read")).ToArray();
            var now = DateTimeOffset.UtcNow;
            return SecurityWarrantSigner.Sign(new SecurityWarrant(
                id, "issuer", subject, "api", grants,
                new SecurityWarrantConstraints(allowedTenants: [tenant]),
                now.AddMinutes(-1), now.AddMinutes(10), nonce, "key-1", null, []), signer ?? Key);
        }

        public void Dispose()
        {
            Key.Dispose();
            OtherKey.Dispose();
        }
    }

    private sealed class KeyResolver(RSA key) : ISecurityWarrantKeyResolver
    {
        public RSA Resolve(string keyId) => key;
    }

    private sealed class TestCompiler : IProviderPlanCompiler, ISecurityInvariantProviderCompiler,
        IProviderSecurityConformanceEvaluator
    {
        public IReadOnlyCollection<string> PreservedSecurityInvariants =>
            SecurityInvariantRegistry.AllInvariants.Select(x => x.Id).ToArray();

        public ProviderSecurityConformanceResult Evaluate(ExecutionIR ir, ProviderPlan plan) =>
            new(plan.Provider, ir.RequiredSecurityInvariants,
                ir.RequiredSecurityInvariants.Where(PreservedSecurityInvariants.Contains).ToArray(), Array.Empty<string>());

        public ProviderPlan Compile(ExecutionIR ir) => new TestPlan();
    }

    private sealed class CountingProvider : IExecutionProvider
    {
        public int ExecutionCount { get; private set; }

        public Task<ExecutionResult> ExecuteAsync(ProviderPlan plan, ExecutionContext context,
            CancellationToken cancellationToken = default)
        {
            ExecutionCount++;
            return Task.FromResult(new ExecutionResult(
                [new ExecutionRow(new Dictionary<string, object?> { ["Name"] = "Alice" })],
                Evidence: ExecutionEvidenceFactory.Create("test", "placeholder", [1], 1, 0)));
        }
    }

    private sealed record TestPlan() : ProviderPlan("test");
}
