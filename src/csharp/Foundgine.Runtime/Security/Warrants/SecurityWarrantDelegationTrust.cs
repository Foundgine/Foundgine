using Foundgine.Core;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Security;
using Foundgine.Core.Semantic.Security.Warrants;

namespace Foundgine.Runtime.Security.Warrants;

/// <summary>Validates that a warrant issuer is actually trusted to delegate the authority it holds.</summary>
public static class SecurityWarrantDelegationTrust
{
    public static void VerifyIssuer(
        SecurityWarrant parent,
        SecurityWarrant child,
        ISecurityWarrantDelegationTrustResolver trust,
        DateTimeOffset now,
        string? tenant = null)
    {
        ArgumentNullException.ThrowIfNull(parent);
        ArgumentNullException.ThrowIfNull(child);
        ArgumentNullException.ThrowIfNull(trust);

        var issuer = trust.Resolve(child.Issuer)
                     ?? throw new InvalidOperationException($"Delegation issuer '{child.Issuer}' is not trusted.");

        if (!issuer.CanDelegate)
            throw new InvalidOperationException(
                "Issuer is trusted for verification but is not authorized to delegate.");
        if (!issuer.AllowsKey(child.KeyId))
            throw new InvalidOperationException("Delegation was not signed by a trusted issuer key.");
        if (issuer.GetKeyState(child.KeyId) != DelegationIssuerKeyState.Active)
            throw new InvalidOperationException("Only an active issuer key may authorize a new delegation.");
        if (!issuer.AllowsAudience(child.Audience))
            throw new InvalidOperationException("Delegation audience is outside issuer trust scope.");
        if (!issuer.AllowsTenant(tenant))
            throw new InvalidOperationException("Delegation tenant is outside issuer trust scope.");
        if (!StringComparer.Ordinal.Equals(child.Issuer, parent.Subject))
            throw new InvalidOperationException("Delegation issuer must be the parent subject.");
        if (!parent.IsTimeValid(now))
            throw new InvalidOperationException("Parent authority is no longer valid.");
        if (child.ExpiresAt > parent.ExpiresAt)
            throw new InvalidOperationException("Delegation cannot extend parent validity.");
        if (child.IssuedAt < parent.IssuedAt)
            throw new InvalidOperationException("Delegation cannot predate parent authority.");
        if (!StringComparer.Ordinal.Equals(child.ParentDigest, parent.Digest))
            throw new InvalidOperationException("Delegation is not bound to the exact parent warrant.");
    }
}
