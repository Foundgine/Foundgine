using System.Security.Cryptography;
using Foundgine.Providers.Tools.MCP;
using Xunit;

namespace Foundgine.Providers.Tools.MCP.Tests;

public sealed class McpApprovalTokenPolicyTests
{
    [Fact]
    public void EnforcesExpiryFutureSkewAndAtomicSingleUse()
    {
        const long now = 1_000_000;
        var store = new InMemoryReplayStore();
        var policy = new FoundgineMcpApprovalTokenPolicy(store, TimeSpan.FromMinutes(5),
            TimeSpan.FromSeconds(30), () => now);
        var claims = new FoundgineMcpApprovalTokenClaims("k", "a1", "fp", "alice", now - 1_000, "{}");
        policy.ValidateAndConsume(claims, "bob");
        Assert.Throws<CryptographicException>(() => policy.ValidateAndConsume(claims, "bob"));
        Assert.Throws<CryptographicException>(() => policy.ValidateAndConsume(
            claims with { ApprovalId = "old", ApprovedAtUnixMilliseconds = now - 300_001 }, "bob"));
        Assert.Throws<CryptographicException>(() => policy.ValidateAndConsume(
            claims with { ApprovalId = "future", ApprovedAtUnixMilliseconds = now + 30_001 }, "bob"));
    }

    [Fact]
    public void ApproverCannotExecuteOwnApprovalAndTheRefusalDoesNotBurnIt()
    {
        const long now = 1_000_000;
        var policy = new FoundgineMcpApprovalTokenPolicy(new InMemoryReplayStore(), unixMillisecondsClock: () => now);
        var claims = new FoundgineMcpApprovalTokenClaims("k", "a1", "fp", "alice", now - 1_000, "{}");

        Assert.Throws<UnauthorizedAccessException>(() => policy.ValidateAndConsume(claims, "alice"));
        policy.ValidateAndConsume(claims, "bob");
    }

    [Fact]
    public void SelfApprovalIsAllowedOnlyWhenTheHostExplicitlyOptsIn()
    {
        const long now = 1_000_000;
        var claims = new FoundgineMcpApprovalTokenClaims("k", "a2", "fp", "alice", now - 1_000, "{}");

        var secureDefault = new FoundgineMcpApprovalTokenPolicy(
            new InMemoryReplayStore(), unixMillisecondsClock: () => now);
        Assert.Throws<UnauthorizedAccessException>(() => secureDefault.ValidateAndConsume(claims, "alice"));

        var explicitOptIn = new FoundgineMcpApprovalTokenPolicy(
            new InMemoryReplayStore(), unixMillisecondsClock: () => now, allowSelfApproval: true);
        explicitOptIn.ValidateAndConsume(claims, "alice");
    }

    private sealed class InMemoryReplayStore : IFoundgineMcpApprovalTokenReplayStore
    {
        private readonly HashSet<string> _ids = new(StringComparer.Ordinal);
        public bool TryConsume(string approvalId, long expiresAtUnixMilliseconds)
        { lock (_ids) return _ids.Add(approvalId); }
    }
}
