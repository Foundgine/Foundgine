using System.Security.Cryptography;

namespace Foundgine.Providers.Tools.MCP;

/// <summary>Atomic, host-owned single-use store for approval ids.</summary>
public interface IFoundgineMcpApprovalTokenReplayStore
{
    /// <summary>Atomically records the id until expiry; false means it was already consumed.</summary>
    bool TryConsume(string approvalId, long expiresAtUnixMilliseconds);
}

/// <summary>Enforces bounded token age, clock skew and one-time use after signature verification.</summary>
public sealed class FoundgineMcpApprovalTokenPolicy
{
    private readonly TimeSpan _maximumAge;
    private readonly TimeSpan _allowedFutureSkew;
    private readonly Func<long> _clock;
    private readonly IFoundgineMcpApprovalTokenReplayStore _replayStore;
    private readonly bool _allowSelfApproval;

    /// <summary>Whether the approver may also execute.</summary>
    public bool AllowSelfApproval => _allowSelfApproval;

    public FoundgineMcpApprovalTokenPolicy(
        IFoundgineMcpApprovalTokenReplayStore replayStore,
        TimeSpan? maximumAge = null,
        TimeSpan? allowedFutureSkew = null,
        Func<long>? unixMillisecondsClock = null,
        bool allowSelfApproval = false)
    {
        _allowSelfApproval = allowSelfApproval;
        _replayStore = replayStore ?? throw new ArgumentNullException(nameof(replayStore));
        _maximumAge = maximumAge ?? TimeSpan.FromMinutes(5);
        _allowedFutureSkew = allowedFutureSkew ?? TimeSpan.FromSeconds(30);
        if (_maximumAge <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(maximumAge));
        if (_allowedFutureSkew < TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(allowedFutureSkew));
        _clock = unixMillisecondsClock ?? (() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
    }

    /// <summary>Maximum accepted token age.</summary>
    public TimeSpan MaximumAge => _maximumAge;

    /// <summary>Tolerated future clock skew.</summary>
    public TimeSpan AllowedFutureSkew => _allowedFutureSkew;

    /// <summary>
    /// Shortest time a superseded signing key must stay verifiable so every token it could still have signed (age plus
    /// skew) verifies until the policy rejects it anyway. Use it as the retention for key rotation.
    /// </summary>
    public TimeSpan MinimumKeyRetention => _maximumAge + _allowedFutureSkew;

    /// <summary>Must be called only after signature verification and before provider execution.</summary>
    /// <param name="claims">The verified token claims.</param>
    /// <param name="executingSubject">
    /// Host-resolved subject presenting the token. It must differ from the approver unless the host set
    /// <c>allowSelfApproval</c>: the approve tool is callable by a model, so one identity doing both is no approval.
    /// </param>
    public void ValidateAndConsume(FoundgineMcpApprovalTokenClaims claims, string executingSubject)
    {
        ArgumentNullException.ThrowIfNull(claims);
        ArgumentException.ThrowIfNullOrWhiteSpace(executingSubject);
        var now = _clock();
        var approvedAt = claims.ApprovedAtUnixMilliseconds;
        var futureLimit = SaturatingAdd(now, checked((long)_allowedFutureSkew.TotalMilliseconds));
        if (approvedAt > futureLimit) throw new CryptographicException("MCP approval token is not yet valid.");
        var expiresAt = SaturatingAdd(approvedAt, checked((long)_maximumAge.TotalMilliseconds));
        if (now >= expiresAt) throw new CryptographicException("MCP approval token has expired.");
        // Before consumption, so a refused caller cannot burn a token meant for someone else.
        if (!_allowSelfApproval && string.Equals(claims.ApprovedBy, executingSubject, StringComparison.Ordinal))
            throw new UnauthorizedAccessException("MCP approval token cannot be executed by the caller who approved it.");
        if (!_replayStore.TryConsume(claims.ApprovalId, expiresAt))
            throw new CryptographicException("MCP approval token has already been consumed.");
    }

    private static long SaturatingAdd(long a, long b)
    {
        try { return checked(a + b); }
        catch (OverflowException) { return b >= 0 ? long.MaxValue : long.MinValue; }
    }
}
