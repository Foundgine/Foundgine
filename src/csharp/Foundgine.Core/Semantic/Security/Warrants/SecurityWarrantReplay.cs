using System.Collections.Concurrent;

namespace Foundgine.Core.Semantic.Security.Warrants;

/// <summary>
/// Single-use replay protection for a signed warrant nonce. Implementations must be atomic: for one
/// (warrantId, nonce) pair exactly one caller, on any host sharing the store, may receive <c>true</c>.
/// </summary>
public interface ISecurityWarrantReplayStore
{
    /// <summary>Records the pair with no known lifetime. Stores cannot expire such entries.</summary>
    bool TryConsume(string warrantId, string nonce);

    /// <summary>
    /// Records the pair until the warrant expires so the store can discard it afterwards. An expired warrant is rejected
    /// by the time check before it reaches the store, so retaining an entry past <paramref name="expiresAt"/> (plus clock
    /// skew) has no security value. The default ignores the expiry and delegates, so existing custom stores keep
    /// working; override it to bound storage (for example a Redis TTL).
    /// </summary>
    bool TryConsume(string warrantId, string nonce, DateTimeOffset expiresAt) => TryConsume(warrantId, nonce);
}
