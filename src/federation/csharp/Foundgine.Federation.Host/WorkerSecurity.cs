using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Extensions.Temporal.Security;

namespace Foundgine.Federation.Host;

/// <summary>
/// The capability activity calls remote domain APIs and runs nothing through the local Foundgine runtime, so its
/// security context grants nothing. It is unsigned on purpose: any attempt to execute with it fails closed.
/// </summary>
public sealed class NoLocalAuthoritySecurityContextFactory : IFoundgineTemporalSecurityContextFactory
{
    private const string Component = "customer360-worker";

    public ValueTask<SecurityExecutionContext> CreateAsync(string tenantId, string initiator,
        CancellationToken cancellationToken = default)
    {
        var now = DateTimeOffset.UtcNow;
        var warrant = new SecurityWarrant(Guid.NewGuid().ToString("N"), Component, initiator, Component, [],
            new SecurityWarrantConstraints(allowedTenants: [tenantId]), now, now.AddMinutes(1),
            Guid.NewGuid().ToString("N"), "none", null, []);
        return ValueTask.FromResult(new SecurityExecutionContext(warrant, initiator, Component, tenantId));
    }
}
