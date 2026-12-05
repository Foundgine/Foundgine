namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>Linearizable lifecycle states for delegation authority.</summary>
public enum SecurityWarrantDelegationState
{
    Active = 0,
    Revoked = 1,
    Compromised = 2
}

/// <summary>Immutable state observed at one linearization point.</summary>
public sealed record SecurityWarrantDelegationStateSnapshot(
    string WarrantId,
    string WarrantDigest,
    SecurityWarrantDelegationState State,
    long Sequence,
    string? ActiveKeyId);

/// <summary>Atomic state transition result.</summary>
public sealed record SecurityWarrantDelegationTransition(
    SecurityWarrantDelegationStateSnapshot Before,
    SecurityWarrantDelegationStateSnapshot After,
    string Operation);
