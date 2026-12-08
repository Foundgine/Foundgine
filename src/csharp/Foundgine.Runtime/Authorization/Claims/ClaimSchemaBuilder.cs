using Foundgine.Runtime.Authorization;

namespace Foundgine.Runtime.Authorization.Claims;

/// <summary>
/// Extensible fluent builder for a transport's untrusted-client claim contract. It composes the model-declared
/// authorization claim formats with transport-specific validators and cross-field rules.
/// </summary>
public class ClaimSchemaBuilder(string verticalName)
{
    private readonly HashSet<string> _reserved = new(StringComparer.OrdinalIgnoreCase);
    private readonly HashSet<string> _hostile = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, IClaimValidator> _validators = new(StringComparer.OrdinalIgnoreCase);
    private string? _expiryKey;
    private TimeSpan? _maxExpiryHorizon;
    private readonly HashSet<string> _evidence = new(StringComparer.OrdinalIgnoreCase);

    public string VerticalName { get; } = string.IsNullOrWhiteSpace(verticalName)
        ? throw new ArgumentException("A vertical name is required.", nameof(verticalName))
        : verticalName.Trim();

    public virtual ClaimSchemaBuilder ReserveIdentity(params string[] keys)
    {
        ArgumentNullException.ThrowIfNull(keys);
        foreach (var key in keys) AddKey(_reserved, key);
        return this;
    }

    public virtual ClaimSchemaBuilder MarkHostile(params string[] keys)
    {
        ArgumentNullException.ThrowIfNull(keys);
        foreach (var key in keys)
        {
            AddKey(_hostile, key);
            _reserved.Add(key.Trim());
        }
        return this;
    }

    public virtual ClaimSchemaBuilder Validate(IClaimValidator validator)
    {
        ArgumentNullException.ThrowIfNull(validator);
        ArgumentException.ThrowIfNullOrWhiteSpace(validator.Key);
        if (!_validators.TryAdd(validator.Key.Trim(), validator))
            throw new InvalidOperationException($"Claim validator '{validator.Key}' is already configured.");
        return this;
    }

    /// <summary>Adds validators for every scope and evidence claim declared by the authorization model.</summary>
    public virtual ClaimSchemaBuilder ValidateModelClaims(FoundgineAuthorizationModel model)
    {
        ArgumentNullException.ThrowIfNull(model);
        foreach (var key in model.ScopeClaims.Concat(model.EvidenceClaims).Distinct(StringComparer.OrdinalIgnoreCase))
            if (!_validators.ContainsKey(key))
                Validate(new ModelClaimValidator(model, key));
        var missing = model.ScopeClaims.Concat(model.EvidenceClaims)
            .Where(key => !_validators.ContainsKey(key)).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        if (missing.Length != 0)
            throw new InvalidOperationException("Authorization uses claims without validators: " + string.Join(", ", missing));
        return this;
    }

    public virtual ClaimSchemaBuilder BindEvidenceToExpiry(string expiryKey, TimeSpan maxHorizon, IEnumerable<string> evidenceKeys)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(expiryKey);
        if (maxHorizon <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(maxHorizon));
        ArgumentNullException.ThrowIfNull(evidenceKeys);
        if (_expiryKey is not null) throw new InvalidOperationException("An expiry claim is already configured.");
        _expiryKey = expiryKey.Trim();
        _maxExpiryHorizon = maxHorizon;
        foreach (var key in evidenceKeys) AddKey(_evidence, key);
        return this;
    }

    public virtual ClaimSchema Build()
    {
        if (!_hostile.IsSubsetOf(_reserved))
            throw new InvalidOperationException("Hostile claims must also be reserved identity claims.");
        var reservedValidators = _validators.Keys.Where(_reserved.Contains).ToArray();
        if (reservedValidators.Length != 0)
            throw new InvalidOperationException("Reserved identity claims cannot have client validators: " + string.Join(", ", reservedValidators));
        if (_expiryKey is not null && !_validators.ContainsKey(_expiryKey))
            throw new InvalidOperationException($"Expiry claim '{_expiryKey}' has no validator.");
        foreach (var key in _evidence)
            if (!_validators.ContainsKey(key)) throw new InvalidOperationException($"Evidence claim '{key}' has no validator.");
        return new ClaimSchema(VerticalName, _reserved, _hostile, _validators, _expiryKey, _maxExpiryHorizon, _evidence);
    }

    private static void AddKey(ISet<string> destination, string key)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(key);
        destination.Add(key.Trim());
    }

}
