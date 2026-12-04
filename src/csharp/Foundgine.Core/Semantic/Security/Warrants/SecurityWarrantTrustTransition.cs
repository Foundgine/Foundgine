using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;

namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>Lifecycle state of a delegation issuer signing key.</summary>
public enum DelegationIssuerKeyState
{
    Active = 0,
    VerificationOnly = 1,
    Retired = 2
}

/// <summary>Atomic execution-time snapshot of issuer trust and issuer-key lifecycle state.</summary>
public sealed record DelegationIssuerTrustSnapshot(
    string Issuer,
    long Sequence,
    string TrustFingerprint,
    string KeyId,
    DelegationIssuerKeyState KeyState)
{
    public void AssertCurrent(ISecurityWarrantDelegationTrustStateResolver resolver)
    {
        ArgumentNullException.ThrowIfNull(resolver);
        var current = resolver.Capture(Issuer, KeyId);
        if (current.Sequence != Sequence ||
            !CryptographicOperations.FixedTimeEquals(
                Convert.FromHexString(current.TrustFingerprint),
                Convert.FromHexString(TrustFingerprint)) ||
            current.KeyState != KeyState)
            throw new InvalidOperationException("Delegation issuer trust or key lifecycle changed during execution.");
    }
}

/// <summary>
/// Provides a versioned, execution-time view of delegation trust. Implementations must
/// publish trust and key-state changes atomically under one monotonically increasing sequence.
/// </summary>
public interface ISecurityWarrantDelegationTrustStateResolver : ISecurityWarrantDelegationTrustResolver
{
    long CurrentSequence { get; }
    DelegationIssuerTrustSnapshot Capture(string issuer, string keyId);
}
