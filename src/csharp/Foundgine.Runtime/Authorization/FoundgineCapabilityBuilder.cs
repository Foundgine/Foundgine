using System.Linq.Expressions;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Configuration;

namespace Foundgine.Runtime.Authorization;

/// <summary>A claim the authenticated principal must carry for a capability, optionally with a specific value.</summary>
internal sealed record AuthorizationEvidenceRequirement(string ClaimName, string? Value, string? Pattern = null, int? MinLength = null, int? MaxLength = null);

/// <summary>Conditions attached to one named capability of one role grant.</summary>
internal sealed record AuthorizationCapabilityCondition(
    string Name,
    AuthorizationPredicate? Predicate,
    string? Error,
    TimeSpan? MaxAge,
    string AuthTimeClaim,
    IReadOnlyList<AuthorizationEvidenceRequirement> Evidence);

/// <summary>
/// Conditions for a named capability. Every condition is checked at decision time and fails closed:
/// a missing, malformed or stale value denies the capability and never widens it. The entity grant's own
/// row predicate still applies on top of anything declared here.
/// </summary>
/// <remarks>
/// Claim values are only as trustworthy as the host's authentication. This builder never reads request input.
/// </remarks>
public sealed class FoundgineCapabilityBuilder<TActor, TEntity>
{
    private AuthorizationPredicate? _predicate;
    private string? _error;
    private TimeSpan? _maxAge;
    private string _authTimeClaim = "auth_time";
    private readonly List<AuthorizationEvidenceRequirement> _evidence = [];

    internal FoundgineCapabilityBuilder() { }

    /// <summary>
    /// Restricts the capability to rows matching the predicate, in addition to the entity grant's row predicate.
    /// The first parameter is the actor; the second is the entity row. Declare it once and combine with <c>&amp;&amp;</c>.
    /// </summary>
    public FoundgineCapabilityBuilder<TActor, TEntity> When(Expression<Func<TActor, TEntity, bool>> predicate)
    {
        ArgumentNullException.ThrowIfNull(predicate);
        if (_predicate is not null || _error is not null)
            throw new InvalidOperationException("When(...) may be declared once per capability; combine conditions with &&.");
        _predicate = AuthorizationPredicateTranslator.TryTranslate(predicate, out _error);
        if (_predicate is not null) _predicate = FoundgineRoleAuthorizationBuilder<TActor>.NormalizeContext(_predicate);
        return this;
    }

    /// <summary>
    /// Expires the capability <paramref name="maxAge"/> after the principal authenticated. The authentication time is read
    /// from a Unix-seconds claim (default <c>auth_time</c>). A missing, malformed or future-dated value denies the capability.
    /// </summary>
    public FoundgineCapabilityBuilder<TActor, TEntity> ValidFor(TimeSpan maxAge, string authTimeClaim = "auth_time")
    {
        if (maxAge <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(maxAge), "The capability lifetime must be positive.");
        ArgumentException.ThrowIfNullOrWhiteSpace(authTimeClaim);
        if (_maxAge is not null) throw new InvalidOperationException("ValidFor(...) may be declared once per capability.");
        _maxAge = maxAge;
        _authTimeClaim = authTimeClaim.Trim();
        return this;
    }

    /// <summary>
    /// Requires the principal to carry a claim, for example <c>RequiresEvidence("amr", "mfa")</c>. Without a value any
    /// value of the claim satisfies the requirement. Multi-valued claims match when any value is equal.
    /// </summary>
    public FoundgineCapabilityBuilder<TActor, TEntity> RequiresEvidence(string claimName, string? value = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        var requirement = new AuthorizationEvidenceRequirement(claimName.Trim(), value);
        if (!_evidence.Contains(requirement)) _evidence.Add(requirement);
        return this;
    }

    /// <summary>
    /// Requires the principal to carry a claim whose value has a given format: a regular expression (matched against the whole
    /// value, so anchor it yourself) and a length range. All arguments must be constants so the generator can mirror them, and
    /// they are positional. The same format applies when the host validates the claim before it reaches the principal.
    /// </summary>
    public FoundgineCapabilityBuilder<TActor, TEntity> RequiresEvidenceFormat(string claimName, string? pattern = null, int minLength = 1, int maxLength = 1024)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        if (minLength < 0 || maxLength < minLength)
            throw new ArgumentOutOfRangeException(nameof(maxLength), "The length range must satisfy 0 <= minLength <= maxLength.");
        if (pattern is not null) _ = new System.Text.RegularExpressions.Regex(pattern, System.Text.RegularExpressions.RegexOptions.CultureInvariant);
        var requirement = new AuthorizationEvidenceRequirement(claimName.Trim(), null, pattern, minLength, maxLength);
        if (!_evidence.Contains(requirement)) _evidence.Add(requirement);
        return this;
    }

    internal AuthorizationCapabilityCondition Build(string name) =>
        new(name, _predicate, _error, _maxAge, _authTimeClaim,
            _evidence.OrderBy(e => e.ClaimName, StringComparer.Ordinal).ThenBy(e => e.Value, StringComparer.Ordinal).ThenBy(e => e.Pattern, StringComparer.Ordinal).ToArray());
}
