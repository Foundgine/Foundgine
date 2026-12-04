using System.Collections.Concurrent;

namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>
/// Records a security compromise rooted at an exact warrant subtree.  Compromise is
/// monotonic: once an authority node is marked compromised it cannot be restored.
/// </summary>
public sealed record SecurityWarrantDelegationCompromise(
    string RootWarrantId,
    string RootWarrantDigest,
    string? CompromisedIssuer,
    string? CompromisedKeyId,
    DateTimeOffset CompromisedAt,
    long Sequence);

/// <summary>Execution-time authority for invalidating an affected delegation subtree.</summary>
public interface ISecurityWarrantDelegationCompromiseStore
{
    long CurrentSequence { get; }

    SecurityWarrantDelegationCompromise Compromise(
        SecurityWarrant root,
        DateTimeOffset now,
        string? compromisedIssuer = null,
        string? compromisedKeyId = null);

    bool IsCompromised(SecurityWarrant warrant);

    bool IsCompromisedByAncestor(SecurityWarrant warrant);

    bool IsCompromisedByIssuerOrKey(SecurityWarrant warrant);
}
