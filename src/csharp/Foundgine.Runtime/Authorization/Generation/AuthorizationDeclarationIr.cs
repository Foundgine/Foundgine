namespace Foundgine.Runtime.Authorization.Generation;

/// <summary>Language-neutral compiler input for generated authorization policies. Schema version 1.</summary>
public sealed record AuthorizationDeclarationIr(
    int SchemaVersion,
    string ActorType,
    IReadOnlyList<AuthorizationClaimIr> Claims,
    IReadOnlyList<AuthorizationEntityIr> Entities,
    IReadOnlyList<AuthorizationRoleIr> Roles,
    IReadOnlyList<AuthorizationOverlayIr> Overlays)
{
    /// <summary>Version 2 adds field selections. A version 1 declaration must not carry them. This is the version the generator emits.</summary>
    public const int CurrentSchemaVersion = 2;

    /// <summary>Version 3 adds capability conditions. The reader accepts it; the generator does not emit it yet.</summary>
    public const int CapabilityConditionsSchemaVersion = 3;

    /// <summary>Returns the canonical declaration order required for deterministic cross-language emission.</summary>
    public AuthorizationDeclarationIr Normalize() => this with
    {
        Claims = Claims.OrderBy(x => x.Member, StringComparer.Ordinal).ToArray(),
        Entities = Entities.OrderBy(x => x.SemanticId, StringComparer.Ordinal).ToArray(),
        Roles = Roles.OrderBy(x => x.Name, StringComparer.Ordinal).Select(role => role with
        {
            Grants = role.Grants.OrderBy(x => x.EntityId, StringComparer.Ordinal).Select(grant => grant with
            {
                Operations = grant.Operations.Distinct().Order().ToArray(),
                Fields = grant.Fields.OrderBy(x => x.Member, StringComparer.Ordinal).Select(x => x with { Operations = x.Operations.Distinct().Order().ToArray() }).ToArray(),
                Relationships = grant.Relationships.OrderBy(x => x.Member, StringComparer.Ordinal).Select(x => x with { Operations = x.Operations.Distinct().Order().ToArray() }).ToArray(),
                Capabilities = grant.Capabilities.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray(),
                CapabilityConditions = grant.CapabilityConditions?.OrderBy(x => x.Capability, StringComparer.Ordinal)
                    .Select(x => x with { Evidence = x.Evidence.Distinct().OrderBy(e => e.ClaimName, StringComparer.Ordinal).ThenBy(e => e.Value, StringComparer.Ordinal).ThenBy(e => e.Pattern, StringComparer.Ordinal).ToArray() }).ToArray(),
                FieldSelection = grant.FieldSelection is null ? null
                    : grant.FieldSelection with { Except = grant.FieldSelection.Except.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray() }
            }).ToArray()
        }).ToArray(),
        Overlays = Overlays.ToArray()
    };

    /// <summary>Validates structural invariants before a generator is allowed to emit source.</summary>
    public IReadOnlyList<string> Validate()
    {
        var errors = new List<string>();
        if (SchemaVersion is < 1 or > CapabilityConditionsSchemaVersion)
            errors.Add($"Unsupported authorization IR schema version '{SchemaVersion}'.");
        if (string.IsNullOrWhiteSpace(ActorType)) errors.Add("Authorization actor type is required.");
        CheckUnique(Claims.Select(x => x.Member), "claim actor member", errors);
        CheckUnique(Entities.Select(x => x.SemanticId), "semantic entity ID", errors);
        CheckUnique(Roles.Select(x => x.Name), "role", errors);
        var entityIds = Entities.Select(x => x.SemanticId).ToHashSet(StringComparer.Ordinal);
        foreach (var role in Roles)
        {
            if (string.IsNullOrWhiteSpace(role.Name)) errors.Add("Role name is required.");
            CheckUnique(role.Grants.Select(x => x.EntityId), $"entity grant in role '{role.Name}'", errors);
            foreach (var grant in role.Grants)
            {
                if (!entityIds.Contains(grant.EntityId)) errors.Add($"Role '{role.Name}' references unknown entity '{grant.EntityId}'.");
                if (grant.Scope == AuthorizationGrantScope.Root && !grant.Operations.Contains(AuthorizationOperationIr.Read))
                    errors.Add($"Role '{role.Name}' declares root scope for '{grant.EntityId}' without read permission.");
                if (SchemaVersion < 2 && grant.FieldSelection is not null)
                    errors.Add($"Role '{role.Name}' / '{grant.EntityId}': field selections require authorization IR schema version 2.");
                if (SchemaVersion < CapabilityConditionsSchemaVersion && grant.CapabilityConditions is { Count: > 0 })
                    errors.Add($"Role '{role.Name}' / '{grant.EntityId}': capability conditions require authorization IR schema version 3.");
                CheckUnique((grant.CapabilityConditions ?? []).Select(x => x.Capability), $"capability condition in role '{role.Name}' / '{grant.EntityId}'", errors);
                foreach (var condition in grant.CapabilityConditions ?? [])
                {
                    if (!grant.Capabilities.Contains(condition.Capability, StringComparer.Ordinal))
                        errors.Add($"Role '{role.Name}' / '{grant.EntityId}': conditions for undeclared capability '{condition.Capability}'.");
                    if (condition.MaxAgeSeconds is <= 0)
                        errors.Add($"Role '{role.Name}' / '{grant.EntityId}': capability '{condition.Capability}' lifetime must be positive.");
                    if (condition.MaxAgeSeconds is not null && string.IsNullOrWhiteSpace(condition.AuthTimeClaim))
                        errors.Add($"Role '{role.Name}' / '{grant.EntityId}': capability '{condition.Capability}' lifetime needs an authentication time claim.");
                    if (condition.Evidence.Any(e => string.IsNullOrWhiteSpace(e.ClaimName)))
                        errors.Add($"Role '{role.Name}' / '{grant.EntityId}': capability '{condition.Capability}' has evidence without a claim name.");
                    foreach (var evidence in condition.Evidence)
                    {
                        if (evidence.MinLength is < 0 || (evidence.MinLength is { } lo && evidence.MaxLength is { } hi && hi < lo))
                            errors.Add($"Role '{role.Name}' / '{grant.EntityId}': capability '{condition.Capability}' evidence '{evidence.ClaimName}' has an invalid length range.");
                        if (evidence.Pattern is not null)
                        {
                            try { _ = new System.Text.RegularExpressions.Regex(evidence.Pattern); }
                            catch (ArgumentException) { errors.Add($"Role '{role.Name}' / '{grant.EntityId}': capability '{condition.Capability}' evidence '{evidence.ClaimName}' has an invalid pattern."); }
                        }
                    }
                }
                CheckUnique(grant.Fields.Select(x => x.Member), $"field grant in role '{role.Name}' / '{grant.EntityId}'", errors);
                CheckUnique(grant.Relationships.Select(x => x.Member), $"relationship grant in role '{role.Name}' / '{grant.EntityId}'", errors);
            }
        }
        foreach (var overlay in Overlays)
            if (string.IsNullOrWhiteSpace(overlay.Target) || string.IsNullOrWhiteSpace(overlay.Source))
                errors.Add("Overlay target and source are required.");
        return errors;
    }

    /// <summary>Applies explicit role overlays in declaration order and returns a fully resolved declaration.</summary>
    public AuthorizationDeclarationIr ResolveOverlays()
    {
        var errors = Validate().ToList();
        if (errors.Count > 0)
            throw new InvalidOperationException("Authorization overlay compilation failed: " + string.Join("; ", errors));
        var roles = Roles.ToDictionary(x => x.Name, x => x, StringComparer.Ordinal);
        for (var index = 0; index < Overlays.Count; index++)
        {
            var overlay = Overlays[index];
            if (!roles.TryGetValue(overlay.Target, out var target))
            {
                errors.Add($"Overlay #{index + 1} ({overlay.Operation}) targets unknown role '{overlay.Target}'.");
                continue;
            }
            if (!roles.TryGetValue(overlay.Source, out var source))
            {
                errors.Add($"Overlay #{index + 1} ({overlay.Operation}) references unknown source role '{overlay.Source}'.");
                continue;
            }
            if (overlay.Target == overlay.Source)
            {
                errors.Add($"Overlay #{index + 1} cannot use role '{overlay.Target}' as both target and source.");
                continue;
            }
            switch (overlay.Operation)
            {
                case AuthorizationOverlayOperation.Add:
                {
                    var grants = target.Grants.ToDictionary(x => x.EntityId, StringComparer.Ordinal);
                    foreach (var grant in source.Grants)
                    {
                        if (!grants.TryAdd(grant.EntityId, grant))
                            errors.Add($"Overlay #{index + 1} add conflict for role '{overlay.Target}', entity '{grant.EntityId}' (source role '{overlay.Source}').");
                    }
                    if (!errors.Any(x => x.Contains($"Overlay #{index + 1}", StringComparison.Ordinal)))
                        roles[overlay.Target] = target with { Grants = grants.Values.OrderBy(x => x.EntityId, StringComparer.Ordinal).ToArray() };
                    break;
                }
                case AuthorizationOverlayOperation.Override:
                    roles[overlay.Target] = target with { Grants = source.Grants.ToArray() };
                    break;
                case AuthorizationOverlayOperation.Narrow:
                {
                    var sourceGrants = source.Grants.ToDictionary(x => x.EntityId, StringComparer.Ordinal);
                    var narrowed = new List<AuthorizationGrantIr>();
                    foreach (var grant in target.Grants)
                        if (sourceGrants.TryGetValue(grant.EntityId, out var constraint))
                        {
                            var intersection = Intersect(grant, constraint);
                            if (intersection.Operations.Count > 0) narrowed.Add(intersection);
                        }
                    roles[overlay.Target] = target with { Grants = narrowed.OrderBy(x => x.EntityId, StringComparer.Ordinal).ToArray() };
                    break;
                }
                default: errors.Add($"Overlay #{index + 1} has unsupported operation '{overlay.Operation}'."); break;
            }
        }
        if (errors.Count > 0)
            throw new InvalidOperationException("Authorization overlay compilation failed: " + string.Join("; ", errors));
        var resolved = this with { Roles = roles.Values.OrderBy(x => x.Name, StringComparer.Ordinal).ToArray(), Overlays = Array.Empty<AuthorizationOverlayIr>() };
        var resolvedErrors = resolved.Validate();
        if (resolvedErrors.Count > 0)
            throw new InvalidOperationException("Resolved authorization declaration is invalid: " + string.Join("; ", resolvedErrors));
        return resolved;
    }

    private static AuthorizationGrantIr Intersect(AuthorizationGrantIr left, AuthorizationGrantIr right)
    {
        var operations = left.Operations.Intersect(right.Operations).Order().ToArray();
        var scope = left.Scope == AuthorizationGrantScope.Nested || right.Scope == AuthorizationGrantScope.Nested
            ? AuthorizationGrantScope.Nested
            : left.Scope == AuthorizationGrantScope.Root && right.Scope == AuthorizationGrantScope.Root
                ? AuthorizationGrantScope.Root : AuthorizationGrantScope.None;
        AuthorizationPredicateIr? predicate = left.Predicate is null ? right.Predicate : right.Predicate is null ? left.Predicate
            : new AuthorizationPredicateIr.And(left.Predicate, right.Predicate);
        static IReadOnlyList<AuthorizationMemberGrantIr> IntersectMembers(
            IReadOnlyList<AuthorizationMemberGrantIr> a, IReadOnlyList<AuthorizationMemberGrantIr> b)
        {
            if (a.Count == 0) return b;
            if (b.Count == 0) return a;
            var rightByName = b.ToDictionary(x => x.Member, StringComparer.Ordinal);
            return a.Where(x => rightByName.ContainsKey(x.Member)).Select(x => new AuthorizationMemberGrantIr(x.Member,
                x.Operations.Intersect(rightByName[x.Member].Operations).Order().ToArray()))
                .Where(x => x.Operations.Count > 0).OrderBy(x => x.Member, StringComparer.Ordinal).ToArray();
        }
        var fields = IntersectMembers(left.Fields, right.Fields);
        var relationships = IntersectMembers(left.Relationships, right.Relationships);
        // Empty member lists mean unrestricted for compatibility. If two explicit restrictions
        // have no common member, fail closed by removing this entity grant during narrowing.
        if ((left.Fields.Count > 0 && right.Fields.Count > 0 && fields.Count == 0) ||
            (left.Relationships.Count > 0 && right.Relationships.Count > 0 && relationships.Count == 0))
            operations = Array.Empty<AuthorizationOperationIr>();
        var capabilities = left.Capabilities.Intersect(right.Capabilities, StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();
        // A narrowed capability must satisfy both sides: predicates AND, the shorter lifetime, all evidence.
        // Two lifetimes measured from different claims cannot be combined, so that capability is dropped (fail closed).
        var conditions = new List<AuthorizationCapabilityConditionIr>();
        foreach (var name in capabilities.ToArray())
        {
            var a = left.CapabilityConditions?.FirstOrDefault(x => x.Capability == name);
            var b = right.CapabilityConditions?.FirstOrDefault(x => x.Capability == name);
            if (a is null || b is null)
            {
                var only = a ?? b;
                if (only is not null) conditions.Add(only);
                continue;
            }
            if (a.MaxAgeSeconds is not null && b.MaxAgeSeconds is not null && a.AuthTimeClaim != b.AuthTimeClaim)
            {
                capabilities = capabilities.Where(x => x != name).ToArray();
                continue;
            }
            var lifetime = a.MaxAgeSeconds is null ? b : b.MaxAgeSeconds is null ? a : a.MaxAgeSeconds <= b.MaxAgeSeconds ? a : b;
            conditions.Add(new AuthorizationCapabilityConditionIr(name,
                a.Predicate is null ? b.Predicate : b.Predicate is null ? a.Predicate : new AuthorizationPredicateIr.And(a.Predicate, b.Predicate),
                lifetime.MaxAgeSeconds, lifetime.AuthTimeClaim, a.Evidence.Concat(b.Evidence).Distinct().ToArray()));
        }
        var selection = left.FieldSelection is null ? right.FieldSelection
            : right.FieldSelection is null ? left.FieldSelection
            : left.FieldSelection.Intersect(right.FieldSelection);
        return new AuthorizationGrantIr(left.EntityId, operations, scope, predicate, fields, relationships, capabilities, selection, conditions);
    }

    private static void CheckUnique(IEnumerable<string> values, string description, List<string> errors)
    {
        foreach (var duplicate in values.Where(x => !string.IsNullOrWhiteSpace(x))
                     .GroupBy(x => x, StringComparer.Ordinal).Where(x => x.Count() > 1).Select(x => x.Key))
            errors.Add($"Duplicate {description} '{duplicate}'.");
    }
}

public sealed record AuthorizationClaimIr(string Member, string ClaimName, AuthorizationScalarType ScalarType);
public sealed record AuthorizationEntityIr(string SemanticId, string SourceType);
public sealed record AuthorizationRoleIr(string Name, IReadOnlyList<AuthorizationGrantIr> Grants);
public sealed record AuthorizationGrantIr(
    string EntityId,
    IReadOnlyList<AuthorizationOperationIr> Operations,
    AuthorizationGrantScope Scope,
    AuthorizationPredicateIr? Predicate,
    IReadOnlyList<AuthorizationMemberGrantIr> Fields,
    IReadOnlyList<AuthorizationMemberGrantIr> Relationships,
    IReadOnlyList<string> Capabilities,
    AuthorizationFieldSelectionIr? FieldSelection = null,
    IReadOnlyList<AuthorizationCapabilityConditionIr>? CapabilityConditions = null);

/// <summary>Conditions of one named capability (schema version 3). Lifetime is seconds since the authentication-time claim.</summary>
public sealed record AuthorizationCapabilityConditionIr(
    string Capability,
    AuthorizationPredicateIr? Predicate,
    long? MaxAgeSeconds,
    string? AuthTimeClaim,
    IReadOnlyList<AuthorizationEvidenceIr> Evidence);

public sealed record AuthorizationEvidenceIr(string ClaimName, string? Value, string? Pattern = null, int? MinLength = null, int? MaxLength = null);

public enum AuthorizationFieldMode { IncludeAll, ExcludeAll }

/// <summary>Field selection: a starting mode and the members that are exceptions to it.</summary>
public sealed record AuthorizationFieldSelectionIr(AuthorizationFieldMode Mode, IReadOnlyList<string> Except)
{
    public static AuthorizationFieldSelectionIr All { get; } = new(AuthorizationFieldMode.IncludeAll, Array.Empty<string>());
    public static AuthorizationFieldSelectionIr None { get; } = new(AuthorizationFieldMode.ExcludeAll, Array.Empty<string>());

    public bool Allows(string member) => (Mode == AuthorizationFieldMode.IncludeAll) != Except.Contains(member, StringComparer.Ordinal);

    public AuthorizationFieldSelectionIr Include(params string[] members)
    {
        if (Mode == AuthorizationFieldMode.IncludeAll && Except.Count == 0)
            throw new InvalidOperationException(
                $"Include({string.Join(", ", members)}) has no effect because every field is already included. Call ExcludeAll() first to build an allow-list.");
        return Mode == AuthorizationFieldMode.IncludeAll ? Remove(members) : Add(members);
    }

    public AuthorizationFieldSelectionIr Exclude(params string[] members) =>
        Mode == AuthorizationFieldMode.IncludeAll ? Add(members) : Remove(members);

    /// <summary>The selection that allows only what both selections allow.</summary>
    public AuthorizationFieldSelectionIr Intersect(AuthorizationFieldSelectionIr other)
    {
        if (Mode == AuthorizationFieldMode.IncludeAll)
            return other.Mode == AuthorizationFieldMode.IncludeAll ? Add(other.Except) : other.Intersect(this);
        return this with { Except = Sorted(Except.Where(other.Allows)) };
    }

    private AuthorizationFieldSelectionIr Add(IEnumerable<string> members) => this with { Except = Sorted(Except.Concat(members)) };
    private AuthorizationFieldSelectionIr Remove(IEnumerable<string> members) => this with { Except = Sorted(Except.Except(members, StringComparer.Ordinal)) };
    private static string[] Sorted(IEnumerable<string> members) => members.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();
}

public sealed record AuthorizationMemberGrantIr(string Member, IReadOnlyList<AuthorizationOperationIr> Operations);
public sealed record AuthorizationOverlayIr(AuthorizationOverlayOperation Operation, string Target, string Source);

public abstract record AuthorizationPredicateIr
{
    public sealed record Constant(bool Value) : AuthorizationPredicateIr;
    public sealed record Actor(string Name) : AuthorizationPredicateIr;
    public sealed record Resource(string Name) : AuthorizationPredicateIr;
    public sealed record Equal(AuthorizationPredicateIr Left, AuthorizationPredicateIr Right) : AuthorizationPredicateIr;
    public sealed record NotEqual(AuthorizationPredicateIr Left, AuthorizationPredicateIr Right) : AuthorizationPredicateIr;
    public sealed record And(AuthorizationPredicateIr Left, AuthorizationPredicateIr Right) : AuthorizationPredicateIr;
    public sealed record Or(AuthorizationPredicateIr Left, AuthorizationPredicateIr Right) : AuthorizationPredicateIr;
    public sealed record Not(AuthorizationPredicateIr Operand) : AuthorizationPredicateIr;
}

public enum AuthorizationScalarType { String, Int32, Int64, Uuid }
public enum AuthorizationOperationIr { Read, Create, Update, Delete }
public enum AuthorizationGrantScope { None, Root, Nested }
public enum AuthorizationOverlayOperation { Add, Override, Narrow }
