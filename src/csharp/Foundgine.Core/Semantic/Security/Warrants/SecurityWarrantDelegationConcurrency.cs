namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>Immutable optimistic-concurrency snapshot for a delegation parent.</summary>
public sealed record SecurityWarrantDelegationConcurrencySnapshot(
    string ParentWarrantId,
    string ParentWarrantDigest,
    long Sequence);

/// <summary>Result of atomically reserving one child slot under a parent warrant.</summary>
public sealed record SecurityWarrantDelegationReservation(
    string ParentWarrantId,
    string ParentWarrantDigest,
    string ChildWarrantId,
    string ChildWarrantDigest,
    string ChildNonce,
    long Sequence);

/// <summary>
/// Serializes delegation issuance per exact parent warrant. Different children may
/// legitimately fork from the same parent, but two writers cannot commit the same
/// child identity/nonce or both commit from the same stale parent sequence.
/// </summary>
public interface ISecurityWarrantDelegationConcurrencyStore
{
    SecurityWarrantDelegationConcurrencySnapshot Capture(SecurityWarrant parent);

    SecurityWarrantDelegationReservation CommitChild(
        SecurityWarrant parent,
        SecurityWarrant child,
        SecurityWarrantDelegationConcurrencySnapshot expected);

    bool IsCommitted(SecurityWarrant child);
}
