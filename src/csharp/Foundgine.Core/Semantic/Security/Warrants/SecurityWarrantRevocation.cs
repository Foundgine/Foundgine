namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>Records a revoked warrant digest. Revocation is monotonic and cannot be undone.</summary>
public sealed record SecurityWarrantRevocation(
    string WarrantId,
    string WarrantDigest,
    DateTimeOffset RevokedAt,
    long Sequence);

/// <summary>Monotonic revocation authority used at execution time.</summary>
public interface ISecurityWarrantRevocationStore
{
    long CurrentSequence { get; }
    SecurityWarrantRevocation Revoke(SecurityWarrant warrant, DateTimeOffset now);
    bool IsRevoked(string warrantId, string warrantDigest);
    bool IsDigestRevoked(string warrantDigest);
}

/// <summary>Result of one atomic revocation lookup: the observed sequence and what was found at that sequence.</summary>
public readonly record struct SecurityWarrantRevocationLookup(long Sequence, bool Revoked, bool AncestorRevoked);

/// <summary>
/// Optional capability: answers the warrant, digest and delegation-ancestor revocation questions together
/// with the sequence they were observed at, as one consistent snapshot. Remote stores can implement this in a
/// single round trip instead of one call per question plus sequence bracketing.
/// </summary>
public interface IBatchedSecurityWarrantRevocationStore : ISecurityWarrantRevocationStore
{
    SecurityWarrantRevocationLookup Lookup(string warrantId, string warrantDigest, IReadOnlyList<string> ancestorDigests);
}

/// <summary>Immutable execution-time view of revocation state.</summary>
public readonly record struct SecurityWarrantRevocationSnapshot(long Sequence)
{
    public static SecurityWarrantRevocationSnapshot Capture(ISecurityWarrantRevocationStore store) =>
        new(store.CurrentSequence);

    public void AssertUnchanged(ISecurityWarrantRevocationStore store)
    {
        ArgumentNullException.ThrowIfNull(store);
        if (store.CurrentSequence != Sequence)
            throw new InvalidOperationException("Authorization revocation state changed during execution.");
    }

    /// <summary>
    /// Compares against a snapshot returned by a fresh, bracketed <c>SecurityWarrantRevocationGuard.Validate</c>,
    /// avoiding a second round of store reads just to re-observe the sequence.
    /// </summary>
    public void AssertUnchanged(SecurityWarrantRevocationSnapshot current)
    {
        if (current.Sequence != Sequence)
            throw new InvalidOperationException("Authorization revocation state changed during execution.");
    }
}
