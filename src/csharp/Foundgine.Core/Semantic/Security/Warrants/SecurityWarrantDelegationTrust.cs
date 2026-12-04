namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>Trust metadata for an identity that is permitted to issue delegated warrants.</summary>
public sealed record DelegationIssuerTrust(
    string Issuer,
    IReadOnlySet<string> SigningKeyIds,
    bool CanDelegate,
    string? Audience = null,
    IReadOnlySet<string>? AllowedTenants = null)
{
    /// <summary>Optional per-key lifecycle state. An omitted state preserves compatibility and treats listed keys as active.</summary>
    public IReadOnlyDictionary<string, DelegationIssuerKeyState> KeyStates { get; init; } =
        new Dictionary<string, DelegationIssuerKeyState>(StringComparer.Ordinal);

    public bool AllowsKey(string keyId) => SigningKeyIds.Contains(keyId);

    public DelegationIssuerKeyState GetKeyState(string keyId) =>
        KeyStates.TryGetValue(keyId, out var state) ? state : DelegationIssuerKeyState.Active;

    public bool AllowsAudience(string audience) =>
        Audience is null || StringComparer.Ordinal.Equals(Audience, audience);

    public bool AllowsTenant(string? tenant) =>
        tenant is null || AllowedTenants is null || AllowedTenants.Count == 0 || AllowedTenants.Contains(tenant);
}

public interface ISecurityWarrantDelegationTrustResolver
{
    DelegationIssuerTrust? Resolve(string issuer);
}
