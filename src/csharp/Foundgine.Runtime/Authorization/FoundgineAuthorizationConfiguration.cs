using System.Linq.Expressions;
using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization.Generation;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Runtime.Authorization;

internal sealed class AuthorizationDefinition(Type actorType) : IFoundgineConfigurationFeature
{
    // Model.Build() validates the authorization declaration together with the rest of the model.
    void IFoundgineConfigurationFeature.Validate(FoundgineConfigurationContext context) =>
        _ = FoundgineAuthorizationModel.Compile(context);

    public Type ActorType { get; } = actorType;
    public Dictionary<string, AuthorizationClaimBinding> Claims { get; } = new(StringComparer.Ordinal);
    public Dictionary<string, List<AuthorizationRuleDefinition>> Roles { get; } = new(StringComparer.Ordinal);
    public List<ClaimScopeDefinition> ClaimScopes { get; } = [];
    public List<ReadOnlyDefinition> ReadOnlyClaims { get; } = [];
}

internal sealed record ClaimScopeDefinition(Type EntityType, string ClaimName, string Member, int MaxValues = FoundgineAuthorizationModel.DefaultMaxScopeValues);
internal sealed record ReadOnlyDefinition(string ClaimName, string Value);

internal sealed record AuthorizationClaimBinding(string Member, string ClaimName, Type Type);
internal sealed record AuthorizationRuleDefinition(
    Type EntityType, bool Nested, AuthorizationPredicate? Predicate, string? Error,
    IReadOnlyList<AuthorizationOperationIr>? Operations = null,
    IReadOnlyList<AuthorizationMemberGrantIr>? Fields = null,
    IReadOnlyList<AuthorizationMemberGrantIr>? Relationships = null,
    IReadOnlyList<string>? Capabilities = null,
    AuthorizationFieldSelectionIr? FieldSelection = null,
    IReadOnlyList<AuthorizationCapabilityCondition>? CapabilityConditions = null);

/// <summary>Declares trusted actor claim bindings and role grants for a Foundgine model.</summary>
public sealed class FoundgineAuthorizationBuilder<TActor>
{
    private readonly AuthorizationDefinition _definition;
    internal FoundgineAuthorizationBuilder(AuthorizationDefinition definition) => _definition = definition;

    /// <summary>Maps an actor member to a claim on the already-authenticated principal.</summary>
    public FoundgineAuthorizationBuilder<TActor> Claim<TValue>(Expression<Func<TActor, TValue>> member, string claimName)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        var reference = ConfigurationExpression.Member(member);
        if (_definition.Claims.ContainsKey(reference.Name))
            throw new InvalidOperationException($"Actor member '{reference.Name}' has more than one claim binding.");
        _definition.Claims.Add(reference.Name, new AuthorizationClaimBinding(reference.Name, claimName.Trim(), reference.Type));
        return this;
    }

    /// <summary>
    /// Narrows reads of <typeparamref name="TEntity"/> to the values of a claim (comma separated, or repeated). A principal
    /// without the claim is not narrowed; a claim with no values denies every row. It can only remove rows, never grant them,
    /// and it applies to every role. The format of the claim follows from the member: <c>int</c> and <c>long</c> members take
    /// positive numbers, <c>Guid</c> members take GUIDs, <c>string</c> members take non-empty text, as a comma-separated list of at
    /// most <paramref name="maxValues"/> values. A malformed claim on the principal denies every row. Hosts check a claim value
    /// before it reaches the principal with <see cref="FoundgineAuthorizationModel.ValidateClaim"/>.
    /// </summary>
    public FoundgineAuthorizationBuilder<TActor> ClaimScope<TEntity>(string claimName, Expression<Func<TEntity, object?>> member,
        int maxValues = FoundgineAuthorizationModel.DefaultMaxScopeValues)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        if (maxValues < 1) throw new ArgumentOutOfRangeException(nameof(maxValues), "A claim scope must allow at least one value.");
        var memberName = ConfigurationExpression.Member(member).Name;
        FoundgineAuthorizationModel.ScopeMemberType(typeof(TEntity), memberName, claimName.Trim());
        var scope = new ClaimScopeDefinition(typeof(TEntity), claimName.Trim(), memberName, maxValues);
        if (_definition.ClaimScopes.Any(x => x.EntityType == scope.EntityType && x.ClaimName == scope.ClaimName))
            throw new InvalidOperationException($"Claim scope '{scope.ClaimName}' is already declared on '{typeof(TEntity).Name}'.");
        _definition.ClaimScopes.Add(scope);
        return this;
    }

    /// <summary>Denies every write while the principal carries this claim value (compared ignoring case).</summary>
    public FoundgineAuthorizationBuilder<TActor> ReadOnlyWhen(string claimName, string value)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        ArgumentException.ThrowIfNullOrWhiteSpace(value);
        _definition.ReadOnlyClaims.Add(new ReadOnlyDefinition(claimName.Trim(), value));
        return this;
    }

    /// <summary>Starts or extends a role declaration. Repeated role calls are additive.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Role(string role)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(role);
        role = role.Trim();
        if (!_definition.Roles.TryGetValue(role, out var rules))
            _definition.Roles.Add(role, rules = []);
        return new FoundgineRoleAuthorizationBuilder<TActor>(rules);
    }
}

/// <summary>Declares the semantic entities a role can read.</summary>
public sealed class FoundgineRoleAuthorizationBuilder<TActor>
{
    private readonly List<AuthorizationRuleDefinition> _rules;
    internal FoundgineRoleAuthorizationBuilder(List<AuthorizationRuleDefinition> rules) => _rules = rules;

    /// <summary>Grants read access to all rows and permits the entity as a query root.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Read<TEntity>() => Add<TEntity>(false, null);

    /// <summary>Grants conditional read access. The first parameter is the actor; the second is the entity row.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Read<TEntity>(Expression<Func<TActor, TEntity, bool>> predicate)
    {
        ArgumentNullException.ThrowIfNull(predicate);
        var translated = AuthorizationPredicateTranslator.TryTranslate(predicate, out var error);
        if (translated is not null) translated = NormalizeContext(translated);
        return Add<TEntity>(false, translated, error);
    }

    /// <summary>Grants access only when traversing from an already-authorized parent; it is not a query root.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> ReadNested<TEntity>() => Add<TEntity>(true, null);

    /// <summary>Explicitly replaces this role's existing entity declaration; intended for a configuration overlay.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> OverrideRead<TEntity>() => Add<TEntity>(false, null, replace: true);

    /// <summary>Explicitly replaces this role's existing row predicate; intended for a configuration overlay.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> OverrideRead<TEntity>(Expression<Func<TActor, TEntity, bool>> predicate)
    {
        ArgumentNullException.ThrowIfNull(predicate);
        var translated = AuthorizationPredicateTranslator.TryTranslate(predicate, out var error);
        if (translated is not null) translated = NormalizeContext(translated);
        return Add<TEntity>(false, translated, error, replace: true);
    }

    /// <summary>Explicitly replaces the declaration with a conditional row predicate; intended for a configuration overlay.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> OverrideReadWhere<TEntity>(Expression<Func<TActor, TEntity, bool>> predicate) => OverrideRead(predicate);

    /// <summary>Explicitly replaces the declaration with nested-only access; intended for a configuration overlay.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> OverrideReadNested<TEntity>() => Add<TEntity>(true, null, replace: true);

    /// <summary>Grants create permission without granting query-root access.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Create<TEntity>() => AddOperation<TEntity>(AuthorizationOperationIr.Create);

    /// <summary>Grants update permission without granting query-root access.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Update<TEntity>() => AddOperation<TEntity>(AuthorizationOperationIr.Update);

    /// <summary>Grants delete permission without granting query-root access.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Delete<TEntity>() => AddOperation<TEntity>(AuthorizationOperationIr.Delete);

    /// <summary>Restricts readable fields to the named direct entity member.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> FieldRead<TEntity, TValue>(Expression<Func<TEntity, TValue>> member) =>
        AddMember<TEntity>(ConfigurationExpression.Member(member).Name, AuthorizationOperationIr.Read, relationship: false);

    /// <summary>Restricts writable fields to the named direct entity member.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> FieldWrite<TEntity, TValue>(Expression<Func<TEntity, TValue>> member) =>
        AddMember<TEntity>(ConfigurationExpression.Member(member).Name, AuthorizationOperationIr.Update, relationship: false);

    /// <summary>Restricts readable relationships to the named direct entity member.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> RelationshipRead<TEntity, TValue>(Expression<Func<TEntity, TValue>> member) =>
        AddMember<TEntity>(ConfigurationExpression.Member(member).Name, AuthorizationOperationIr.Read, relationship: true);

    /// <summary>Restricts readable relationships by their semantic name, for models whose relationship names differ from CLR member names.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> RelationshipRead<TEntity>(string semanticRelationshipName) =>
        AddSemanticRelationship<TEntity>(semanticRelationshipName, AuthorizationOperationIr.Read);

    /// <summary>Restricts writable relationships to the named direct entity member.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> RelationshipWrite<TEntity, TValue>(Expression<Func<TEntity, TValue>> member) =>
        AddMember<TEntity>(ConfigurationExpression.Member(member).Name, AuthorizationOperationIr.Update, relationship: true);

    /// <summary>Restricts writable relationships by their semantic name, for models whose relationship names differ from CLR member names.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> RelationshipWrite<TEntity>(string semanticRelationshipName) =>
        AddSemanticRelationship<TEntity>(semanticRelationshipName, AuthorizationOperationIr.Update);

    private FoundgineRoleAuthorizationBuilder<TActor> AddSemanticRelationship<TEntity>(string member, AuthorizationOperationIr operation)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(member);
        return AddMember<TEntity>(member.Trim(), operation, relationship: true);
    }

    /// <summary>
    /// Restricts which scalar fields this role may read and write on the entity. Every field is included until narrowed:
    /// <c>.Fields&lt;Customer&gt;(f =&gt; f.ExcludeAll().Include(x =&gt; x.Id, x =&gt; x.Name))</c>.
    /// Declaring fields grants no operation by itself.
    /// </summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Fields<TEntity>(Action<FoundgineFieldSelectionBuilder<TEntity>> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        var index = FindOrCreate<TEntity>();
        var builder = new FoundgineFieldSelectionBuilder<TEntity>(_rules[index].FieldSelection);
        configure(builder);
        _rules[index] = _rules[index] with { FieldSelection = builder.Selection };
        return this;
    }

    /// <summary>Grants a named capability on an entity.</summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Capability<TEntity>(string name)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        var index = FindOrCreate<TEntity>();
        var rule = _rules[index];
        var capabilities = (rule.Capabilities ?? Array.Empty<string>()).Append(name.Trim()).Distinct(StringComparer.Ordinal).ToArray();
        _rules[index] = rule with { Capabilities = capabilities };
        return this;
    }

    /// <summary>
    /// Grants a named capability that is only effective while its conditions hold: a capability-specific row predicate
    /// (<c>When</c>), a lifetime since authentication (<c>ValidFor</c>) and required evidence claims (<c>RequiresEvidence</c>).
    /// The entity grant's row predicate still applies. Declare a capability once per role and entity.
    /// </summary>
    public FoundgineRoleAuthorizationBuilder<TActor> Capability<TEntity>(string name,
        Action<FoundgineCapabilityBuilder<TActor, TEntity>> configure)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        ArgumentNullException.ThrowIfNull(configure);
        name = name.Trim();
        var index = FindOrCreate<TEntity>();
        var rule = _rules[index];
        if ((rule.Capabilities ?? Array.Empty<string>()).Contains(name, StringComparer.Ordinal))
            throw new InvalidOperationException($"Capability '{name}' is already declared on '{typeof(TEntity).Name}' for this role; declare it once, with its conditions.");
        var builder = new FoundgineCapabilityBuilder<TActor, TEntity>();
        configure(builder);
        var conditions = (rule.CapabilityConditions ?? Array.Empty<AuthorizationCapabilityCondition>()).Append(builder.Build(name)).ToArray();
        var capabilities = (rule.Capabilities ?? Array.Empty<string>()).Append(name).ToArray();
        _rules[index] = rule with { Capabilities = capabilities, CapabilityConditions = conditions };
        return this;
    }

    private FoundgineRoleAuthorizationBuilder<TActor> AddOperation<TEntity>(AuthorizationOperationIr operation)
    {
        var index = FindOrCreate<TEntity>();
        var rule = _rules[index];
        var operations = (rule.Operations ?? new[] { AuthorizationOperationIr.Read }).Append(operation).Distinct().ToArray();
        _rules[index] = rule with { Operations = operations };
        return this;
    }

    private FoundgineRoleAuthorizationBuilder<TActor> AddMember<TEntity>(string member, AuthorizationOperationIr operation, bool relationship)
    {
        var index = FindOrCreate<TEntity>();
        var rule = _rules[index];
        var source = relationship ? rule.Relationships : rule.Fields;
        var grants = (source ?? Array.Empty<AuthorizationMemberGrantIr>()).ToDictionary(x => x.Member, StringComparer.Ordinal);
        var current = grants.TryGetValue(member, out var existing) ? existing.Operations : Array.Empty<AuthorizationOperationIr>();
        grants[member] = new AuthorizationMemberGrantIr(member, current.Append(operation).Distinct().ToArray());
        _rules[index] = relationship ? rule with { Relationships = grants.Values.ToArray() } : rule with { Fields = grants.Values.ToArray() };
        return this;
    }

    private int FindOrCreate<TEntity>()
    {
        var existing = _rules.FindIndex(r => r.EntityType == typeof(TEntity));
        if (existing >= 0) return existing;
        _rules.Add(new AuthorizationRuleDefinition(typeof(TEntity), true, null, null,
            Array.Empty<AuthorizationOperationIr>(), Array.Empty<AuthorizationMemberGrantIr>(), Array.Empty<AuthorizationMemberGrantIr>(), Array.Empty<string>()));
        return _rules.Count - 1;
    }

    private FoundgineRoleAuthorizationBuilder<TActor> Add<TEntity>(bool nested, AuthorizationPredicate? predicate, string? error = null, bool replace = false)
    {
        var existing = _rules.FindIndex(r => r.EntityType == typeof(TEntity));
        // Fields(...)/Capability(...) may come first; they create a placeholder without operations that the read completes.
        if (existing >= 0 && !replace && _rules[existing].Operations is { Count: 0 })
        {
            _rules[existing] = _rules[existing] with { Nested = nested, Predicate = predicate, Error = error, Operations = null };
            return this;
        }
        if (existing >= 0 && !replace)
            throw new InvalidOperationException($"Entity '{typeof(TEntity).Name}' is already declared for this role. Use OverrideRead(...) in an explicit overlay to replace it.");
        var declaration = new AuthorizationRuleDefinition(typeof(TEntity), nested, predicate, error);
        if (existing >= 0) _rules[existing] = declaration;
        else _rules.Add(declaration);
        return this;
    }

    internal static AuthorizationPredicate NormalizeContext(AuthorizationPredicate node) =>
        node.Kind switch
        {
            AuthorizationPredicateKind.ContextParameter => node with { Name = "user" },
            AuthorizationPredicateKind.ResourceParameter => node with { Name = "resource" },
            _ => node with
            {
                Left = node.Left is null ? null : NormalizeContext(node.Left),
                Right = node.Right is null ? null : NormalizeContext(node.Right)
            }
        };
}

/// <summary>
/// Compiled runtime authorization view of fluent declarations. This is the provider-independent IR/runtime bridge;
/// it is not itself a claim of build-time AOT generation. The source-generator integration is a separate layer.
/// </summary>
public sealed class FoundgineAuthorizationModel
{
    private readonly IReadOnlyDictionary<string, AuthorizationClaimBinding> _claims;
    private readonly IReadOnlyDictionary<string, AuthorizationRuleDefinition[]> _roles;
    private readonly IReadOnlyDictionary<Type, string> _entities;
    private ClaimScopeDefinition[] _claimScopes = [];
    private ReadOnlyDefinition[] _readOnlyClaims = [];
    /// <summary>The most values a claim scope accepts unless the configuration says otherwise.</summary>
    public const int DefaultMaxScopeValues = 64;
    // CLR types the generated host declared as semantic entities, including ones no role grants anything on.
    private IReadOnlySet<Type> _declaredTypes = new HashSet<Type>();

    internal FoundgineAuthorizationModel(
        IReadOnlyDictionary<string, AuthorizationClaimBinding> claims,
        IReadOnlyDictionary<string, AuthorizationRuleDefinition[]> roles,
        IReadOnlyDictionary<Type, string> entities)
    {
        _claims = claims;
        _roles = roles;
        _entities = entities;
    }

    /// <summary>
    /// Creates the runtime authorization view from compiler-emitted IR. This path does not execute or
    /// compile the application's fluent declaration; entity CLR types are supplied by generated code's host.
    /// </summary>
    public static FoundgineAuthorizationModel FromGeneratedDeclaration(
        AuthorizationDeclarationIr declaration,
        IReadOnlyDictionary<string, Type> entityTypes)
    {
        ArgumentNullException.ThrowIfNull(declaration);
        ArgumentNullException.ThrowIfNull(entityTypes);
        declaration = declaration.ResolveOverlays();
        var errors = declaration.Validate().ToList();
        if (errors.Count > 0)
            throw new InvalidOperationException("Generated Foundgine authorization declaration is invalid: " + string.Join("; ", errors));
        var claims = new Dictionary<string, AuthorizationClaimBinding>(StringComparer.Ordinal);
        foreach (var claim in declaration.Claims)
        {
            var type = claim.ScalarType switch
            {
                AuthorizationScalarType.String => typeof(string),
                AuthorizationScalarType.Int32 => typeof(int),
                AuthorizationScalarType.Int64 => typeof(long),
                AuthorizationScalarType.Uuid => typeof(Guid),
                _ => throw new ArgumentOutOfRangeException(nameof(declaration))
            };
            claims.Add(claim.Member, new AuthorizationClaimBinding(claim.Member, claim.ClaimName, type));
        }

        var entities = new Dictionary<Type, string>();
        foreach (var entity in declaration.Entities)
        {
            if (!entityTypes.TryGetValue(entity.SourceType, out var type))
            {
                errors.Add($"Generated authorization entity '{entity.SemanticId}' requires CLR type '{entity.SourceType}'.");
                continue;
            }
            if (entities.ContainsKey(type)) errors.Add($"Generated authorization maps CLR type '{type.Name}' more than once.");
            else entities.Add(type, entity.SemanticId);
        }

        var roles = new Dictionary<string, AuthorizationRuleDefinition[]>(StringComparer.Ordinal);
        foreach (var role in declaration.Roles)
        {
            var rules = new List<AuthorizationRuleDefinition>();
            foreach (var grant in role.Grants)
            {
                var entity = declaration.Entities.FirstOrDefault(x => x.SemanticId == grant.EntityId);
                if (entity is null || !entityTypes.TryGetValue(entity.SourceType, out var type)) continue;
                if (grant.Operations.Count == 0) continue;
                var predicate = grant.Predicate is null ? null : ConvertPredicate(grant.Predicate);
                if (predicate is not null)
                    ValidateGeneratedPredicate(grant.Predicate!, claims, errors, role.Name);
                var conditions = (grant.CapabilityConditions ?? []).Select(condition =>
                {
                    if (condition.Predicate is not null) ValidateGeneratedPredicate(condition.Predicate, claims, errors, role.Name);
                    return new AuthorizationCapabilityCondition(condition.Capability,
                        condition.Predicate is null ? null : ConvertPredicate(condition.Predicate), null,
                        condition.MaxAgeSeconds is null ? null : TimeSpan.FromSeconds(condition.MaxAgeSeconds.Value),
                        condition.AuthTimeClaim ?? "auth_time",
                        condition.Evidence.Select(e => new AuthorizationEvidenceRequirement(e.ClaimName, e.Value, e.Pattern, e.MinLength, e.MaxLength)).ToArray());
                }).ToArray();
                rules.Add(new AuthorizationRuleDefinition(type, grant.Scope != AuthorizationGrantScope.Root, predicate, null,
                    grant.Operations, grant.Fields, grant.Relationships, grant.Capabilities, grant.FieldSelection, conditions));
                ValidateSelectionMembers(grant.FieldSelection, type, errors, role.Name);
            }
            roles.Add(role.Name, rules.ToArray());
        }
        if (errors.Count > 0) throw new InvalidOperationException("Generated Foundgine authorization declaration is invalid: " + string.Join("; ", errors));
        return new FoundgineAuthorizationModel(claims, roles, entities) { _declaredTypes = entityTypes.Values.ToHashSet() };
    }

    private static void ValidateGeneratedPredicate(AuthorizationPredicateIr predicate,
        IReadOnlyDictionary<string, AuthorizationClaimBinding> claims, List<string> errors, string role)
    {
        switch (predicate)
        {
            case AuthorizationPredicateIr.Actor actor when !claims.ContainsKey(actor.Name):
                errors.Add($"Role '{role}': actor member '{actor.Name}' has no generated claim binding.");
                break;
            case AuthorizationPredicateIr.Equal equal:
                ValidateGeneratedPredicate(equal.Left, claims, errors, role);
                ValidateGeneratedPredicate(equal.Right, claims, errors, role);
                break;
            case AuthorizationPredicateIr.NotEqual notEqualNode:
                ValidateGeneratedPredicate(notEqualNode.Left, claims, errors, role);
                ValidateGeneratedPredicate(notEqualNode.Right, claims, errors, role);
                break;
            case AuthorizationPredicateIr.And andNode:
                ValidateGeneratedPredicate(andNode.Left, claims, errors, role);
                ValidateGeneratedPredicate(andNode.Right, claims, errors, role);
                break;
            case AuthorizationPredicateIr.Or orNode:
                ValidateGeneratedPredicate(orNode.Left, claims, errors, role);
                ValidateGeneratedPredicate(orNode.Right, claims, errors, role);
                break;
            case AuthorizationPredicateIr.Not notNode:
                ValidateGeneratedPredicate(notNode.Operand, claims, errors, role);
                break;
        }
    }

    private static AuthorizationPredicate ConvertPredicate(AuthorizationPredicateIr predicate) => predicate switch
    {
        AuthorizationPredicateIr.Constant value => AuthorizationPredicate.Constant(value.Value ? "true" : "false"),
        AuthorizationPredicateIr.Actor actor => AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("user"), actor.Name),
        AuthorizationPredicateIr.Resource resource => AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("resource"), resource.Name),
        AuthorizationPredicateIr.Equal equal => AuthorizationPredicate.Equal(ConvertPredicate(equal.Left), ConvertPredicate(equal.Right)),
        AuthorizationPredicateIr.NotEqual notEqualNode => AuthorizationPredicate.NotEqual(ConvertPredicate(notEqualNode.Left), ConvertPredicate(notEqualNode.Right)),
        AuthorizationPredicateIr.And andNode => AuthorizationPredicate.And(ConvertPredicate(andNode.Left), ConvertPredicate(andNode.Right)),
        AuthorizationPredicateIr.Or orNode => AuthorizationPredicate.Or(ConvertPredicate(orNode.Left), ConvertPredicate(orNode.Right)),
        AuthorizationPredicateIr.Not notNode => AuthorizationPredicate.Not(ConvertPredicate(notNode.Operand)),
        _ => throw new ArgumentOutOfRangeException(nameof(predicate))
    };

    private IReadOnlyList<string>? _roleNames;
    private IReadOnlyList<FoundgineDeclaredClaim>? _declaredClaims;

    /// <summary>The fixed list of declared roles. Overlays and warrant registration can only use these.</summary>
    public IReadOnlyList<string> Roles => _roleNames ??= Array.AsReadOnly(_roles.Keys.Order(StringComparer.Ordinal).ToArray());

    internal static Type ScopeMemberType(Type entityType, string member, string claim)
    {
        var raw = entityType.GetProperty(member)?.PropertyType ?? entityType.GetField(member)?.FieldType
            ?? throw new InvalidOperationException($"Claim scope '{claim}': '{entityType.Name}' has no member '{member}'.");
        var type = Nullable.GetUnderlyingType(raw) ?? raw;
        if (IsSupportedScopeScalar(type)) return type;

        // Strongly typed IDs (for example readonly record struct WarehouseId(int Value))
        // are common domain keys. Claims use the stable wire representation of their
        // underlying scalar, while the entity member remains strongly typed.
        var valueType = type.GetProperty("Value")?.PropertyType ?? type.GetField("Value")?.FieldType;
        valueType = valueType is null ? null : Nullable.GetUnderlyingType(valueType) ?? valueType;
        if (valueType is not null && IsSupportedScopeScalar(valueType)) return valueType;

        throw new InvalidOperationException($"Claim scope '{claim}': member '{member}' has unsupported type '{type.Name}'; use string, int, long, Guid or a value type wrapping one of these in a Value member.");
    }


    private static bool IsSupportedScopeScalar(Type type) =>
        type == typeof(string) || type == typeof(int) || type == typeof(long) || type == typeof(Guid);

    private static bool TryParseScopeValue(Type type, string raw, out object? value)
    {
        value = null;
        if (type == typeof(string)) { value = raw; return raw.Length > 0; }
        if (type == typeof(int) && int.TryParse(raw, System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var i) && i > 0) { value = i; return true; }
        if (type == typeof(long) && long.TryParse(raw, System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var l) && l > 0) { value = l; return true; }
        if (type == typeof(Guid) && Guid.TryParse(raw, out var g)) { value = g; return true; }
        return false;
    }

    private static string ScopeFormat(Type type) => type == typeof(Guid) ? "Must be a comma-separated list of GUIDs."
        : type == typeof(string) ? "Must be a comma-separated list of non-empty values."
        : "Must be a comma-separated list of positive integers.";

    private static object ToTypedArray(Type type, List<object> values) =>
        type == typeof(int) ? values.Cast<int>().ToArray()
        : type == typeof(long) ? values.Cast<long>().ToArray()
        : type == typeof(Guid) ? values.Cast<Guid>().ToArray()
        : values.Cast<string>().ToArray();

    private static bool PatternMatches(string pattern, string value)
    {
        try { return System.Text.RegularExpressions.Regex.IsMatch(value, pattern, System.Text.RegularExpressions.RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(100)); }
        catch (System.Text.RegularExpressions.RegexMatchTimeoutException) { return false; }
    }

    private static string? EvidenceFormatError(AuthorizationEvidenceRequirement requirement, string value)
    {
        var lowest = requirement.MinLength ?? 0;
        var highest = requirement.MaxLength ?? int.MaxValue;
        if (value.Length < lowest || value.Length > highest)
            return requirement.MaxLength is null ? $"Must be at least {lowest} characters." : $"Must be between {lowest} and {highest} characters.";
        if (requirement.Pattern is not null && !PatternMatches(requirement.Pattern, value))
            return "Does not match the required format.";
        return null;
    }

    /// <summary>
    /// Checks a claim value against what this model declares for the claim: the member type and value count of every
    /// claim scope that uses it, and the pattern and length of every evidence requirement that names it. Returns null when
    /// the model does not act on the claim. A claim that is also checked elsewhere (a read-only marker, a spoofing rule) is
    /// not covered here.
    /// </summary>
    public ClaimCheck? ValidateClaim(string claimName, string value)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        ArgumentNullException.ThrowIfNull(value);
        var scopes = _claimScopes.Where(scope => string.Equals(scope.ClaimName, claimName, StringComparison.Ordinal)).ToArray();
        var evidence = _roles.Values.SelectMany(rules => rules)
            .SelectMany(rule => rule.CapabilityConditions ?? Array.Empty<AuthorizationCapabilityCondition>())
            .SelectMany(condition => condition.Evidence)
            .Where(requirement => string.Equals(requirement.ClaimName, claimName, StringComparison.Ordinal)).ToArray();
        if (scopes.Length == 0 && evidence.Length == 0) return null;

        object? typed = null;
        foreach (var scope in scopes)
        {
            var type = ScopeMemberType(scope.EntityType, scope.Member, scope.ClaimName);
            var items = value.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).Distinct(StringComparer.Ordinal).ToArray();
            if (items.Length == 0 || items.Length > scope.MaxValues)
                return ClaimCheck.Invalid($"Must contain between 1 and {scope.MaxValues} values.");
            var parsed = new List<object>();
            foreach (var item in items)
            {
                if (!TryParseScopeValue(type, item, out var parsedValue)) return ClaimCheck.Invalid(ScopeFormat(type));
                parsed.Add(parsedValue!);
            }
            typed = ToTypedArray(type, parsed);
        }
        foreach (var requirement in evidence)
            if (EvidenceFormatError(requirement, value) is { } error) return ClaimCheck.Invalid(error);
        return new ClaimCheck(true, null, typed ?? value);
    }

    /// <summary>Claim names that narrow reads and named operations through <c>ClaimScope</c>, ordered by name.</summary>
    public IReadOnlyList<string> ScopeClaims => _claimScopes.Select(s => s.ClaimName).Distinct(StringComparer.Ordinal)
        .Order(StringComparer.Ordinal).ToArray();

    /// <summary>
    /// Every declared <c>ClaimScope</c> as (semantic entity, claim, member), ordered. Compilers that do not enforce rows
    /// themselves (the workflow metadata compiler) use it to record what the owning domain will require.
    /// </summary>
    public IReadOnlyList<FoundgineDeclaredScope> Scopes => _claimScopes
        .Where(s => _entities.ContainsKey(s.EntityType))
        .Select(s => new FoundgineDeclaredScope(_entities[s.EntityType], s.ClaimName, s.Member))
        .OrderBy(s => s.Entity, StringComparer.Ordinal).ThenBy(s => s.ClaimName, StringComparer.Ordinal).ToArray();

    /// <summary>Claim names that make a caller read-only through <c>ReadOnlyWhen</c>, ordered by name.</summary>
    public IReadOnlyList<string> ReadOnlyClaims => _readOnlyClaims.Select(r => r.ClaimName).Distinct(StringComparer.Ordinal)
        .Order(StringComparer.Ordinal).ToArray();

    /// <summary>Claim names that any role's named operations require as evidence, ordered by name.</summary>
    public IReadOnlyList<string> EvidenceClaims => _roles.Values.SelectMany(rules => rules)
        .SelectMany(rule => rule.CapabilityConditions ?? Array.Empty<AuthorizationCapabilityCondition>())
        .SelectMany(condition => condition.Evidence.Select(e => e.ClaimName))
        .Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();

    /// <summary>
    /// Describes what a declared role may read, write and invoke, entity by entity. The answers are computed by the
    /// enforcing policy for a caller that holds only the role, so they describe the role's grants and nothing about a
    /// particular caller's claims, row predicates, claim scopes or read-only rules.
    /// </summary>
    public RolePermissions DescribeRole(string role)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(role);
        if (!_roles.TryGetValue(role, out var rules))
            throw new ArgumentException($"Role '{role}' is not declared.", nameof(role));
        var principal = new ClaimsPrincipal(new ClaimsIdentity([new Claim(ClaimTypes.Role, role)], "Foundgine", ClaimTypes.Name, ClaimTypes.Role));
        var policy = new FluentAuthorizationPolicy(this, () => principal, TimeProvider.System);
        var entities = rules.Where(rule => _entities.ContainsKey(rule.EntityType))
            .GroupBy(rule => _entities[rule.EntityType], StringComparer.Ordinal)
            .OrderBy(group => group.Key, StringComparer.Ordinal)
            .Select(group => new EntityPermissions(
                group.Key,
                group.All(rule => rule.Nested),
                group.SelectMany(rule => rule.Operations ?? [AuthorizationOperationIr.Read]).Distinct().Order().ToArray(),
                group.SelectMany(rule => (rule.Capabilities ?? []).Select(name =>
                {
                    var condition = ConditionFor(rule, name);
                    return new CapabilityPermission(name, rule.Operations ?? [AuthorizationOperationIr.Read],
                        condition?.Evidence.Select(e => e.ClaimName).ToArray() ?? [], condition?.MaxAge, condition?.Predicate is not null);
                })).ToArray(),
                policy))
            .ToArray();
        return new RolePermissions(role, entities);
    }

    /// <summary>The fixed list of declared actor claim bindings.</summary>
    public IReadOnlyList<FoundgineDeclaredClaim> Claims => _declaredClaims ??= Array.AsReadOnly(_claims.Values
        .OrderBy(c => c.Member, StringComparer.Ordinal).Select(c => new FoundgineDeclaredClaim(c.Member, c.ClaimName)).ToArray());

    /// <summary>
    /// The entity capabilities a declared role needs in a warrant: one per declared operation, nothing implied.
    /// Row predicates, field selections and capability conditions are still enforced by the policy at execution time.
    /// </summary>
    public IReadOnlyList<FoundgineDeclaredCapability> RoleCapabilities(string role)
    {
        if (!_roles.TryGetValue(role, out var rules)) return [];
        return rules.Where(rule => _entities.ContainsKey(rule.EntityType))
            .SelectMany(rule => (rule.Operations ?? [AuthorizationOperationIr.Read]).Select(operation =>
            {
                var name = operation.ToString().ToLowerInvariant();
                return new FoundgineDeclaredCapability($"{_entities[rule.EntityType]}.{name}", name);
            }))
            .Distinct().OrderBy(c => c.Capability, StringComparer.Ordinal).ToArray();
    }

    /// <summary>
    /// Returns a new model with a fluent overlay applied. An overlay can refine the declared roles, using the declared
    /// claims; it cannot introduce a role or a claim. This model is not modified.
    /// </summary>
    public FoundgineAuthorizationModel WithOverlay<TActor>(Action<FoundgineAuthorizationOverlayBuilder<TActor>> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        var roles = _roles.ToDictionary(pair => pair.Key, pair => pair.Value.ToList(), StringComparer.Ordinal);
        configure(new FoundgineAuthorizationOverlayBuilder<TActor>(roles));

        var errors = new List<string>();
        foreach (var (role, rules) in roles)
            foreach (var rule in rules)
                ValidateRule(role, rule, typeof(TActor), _entities, _claims, errors);
        ThrowIfInvalid(errors);
        return new FoundgineAuthorizationModel(_claims, roles.ToDictionary(p => p.Key, p => p.Value.ToArray(), StringComparer.Ordinal), _entities)
        {
            _claimScopes = _claimScopes,
            _readOnlyClaims = _readOnlyClaims,
            _declaredTypes = _declaredTypes
        };
    }
    public IReadOnlyCollection<string> Entities => _entities.Values.Distinct(StringComparer.Ordinal).ToArray();

    /// <summary>Returns a new model that also narrows reads of an entity by a claim. Used by generated factories.</summary>
    public FoundgineAuthorizationModel WithClaimScope(Type entityType, string claimName, string member, int maxValues = DefaultMaxScopeValues)
    {
        ArgumentNullException.ThrowIfNull(entityType);
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        ArgumentException.ThrowIfNullOrWhiteSpace(member);
        // An entity the host declared but no role grants anything on has no readable rows to narrow. Keep the scope so
        // its claim name stays a valid allow-list name; Narrow ignores it because the entity has no grants.
        if (!_entities.ContainsKey(entityType) && !_declaredTypes.Contains(entityType))
            throw new InvalidOperationException($"Claim scope '{claimName}' targets '{entityType.Name}', which is not a semantic entity.");
        if (maxValues < 1) throw new ArgumentOutOfRangeException(nameof(maxValues), "A claim scope must allow at least one value.");
        ScopeMemberType(entityType, member, claimName);
        return new FoundgineAuthorizationModel(_claims, _roles, _entities)
        {
            _claimScopes = [.. _claimScopes, new ClaimScopeDefinition(entityType, claimName, member, maxValues)],
            _readOnlyClaims = _readOnlyClaims,
            _declaredTypes = _declaredTypes
        };
    }

    /// <summary>Returns a new model that also denies writes for a claim value. Used by generated factories.</summary>
    public FoundgineAuthorizationModel WithReadOnlyWhen(string claimName, string value)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(claimName);
        ArgumentException.ThrowIfNullOrWhiteSpace(value);
        return new FoundgineAuthorizationModel(_claims, _roles, _entities)
        {
            _claimScopes = _claimScopes,
            _readOnlyClaims = [.. _readOnlyClaims, new ReadOnlyDefinition(claimName, value)],
            _declaredTypes = _declaredTypes
        };
    }

    /// <summary>
    /// Returns a policy for an identity the host has already authenticated and a set of claims it has already validated.
    /// </summary>
    /// <param name="role">The authenticated role.</param>
    /// <param name="identity">Server-derived claims such as the tenant. <paramref name="claims"/> cannot replace them.</param>
    /// <param name="claims">Additional validated claims. Identity and role keys in this set are ignored.</param>
    /// <param name="allowLists">Server-side allow-lists by scope claim name; intersected with the claim when both exist.</param>
    /// <param name="readOnly">True denies every write.</param>
    /// <param name="timeProvider">Clock for capability lifetimes.</param>
    public ISemanticAuthorizationPolicy CreatePolicy(
        string role,
        IReadOnlyDictionary<string, string> identity,
        IReadOnlyDictionary<string, string>? claims = null,
        IReadOnlyDictionary<string, IReadOnlyCollection<string>>? allowLists = null,
        bool readOnly = false,
        TimeProvider? timeProvider = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(role);
        ArgumentNullException.ThrowIfNull(identity);
        var values = new List<Claim>();
        foreach (var (name, value) in identity)
        {
            ArgumentException.ThrowIfNullOrWhiteSpace(value, name);
            values.Add(new Claim(name, value));
        }
        values.Add(new Claim(ClaimTypes.Role, role));
        var reserved = new HashSet<string>(identity.Keys, StringComparer.OrdinalIgnoreCase) { "role", ClaimTypes.Role };
        reserved.UnionWith(_claims.Values.Select(c => c.ClaimName));
        values.AddRange((claims ?? new Dictionary<string, string>())
            .Where(pair => !reserved.Contains(pair.Key))
            .Select(pair => new Claim(pair.Key, pair.Value)));
        var principal = new ClaimsPrincipal(new ClaimsIdentity(values, "Foundgine", ClaimTypes.Name, ClaimTypes.Role));

        // A misspelled allow-list name would silently leave the caller unrestricted.
        var lists = new Dictionary<string, IReadOnlyCollection<string>>(StringComparer.OrdinalIgnoreCase);
        foreach (var (name, list) in allowLists ?? new Dictionary<string, IReadOnlyCollection<string>>())
        {
            if (!_claimScopes.Any(s => string.Equals(s.ClaimName, name, StringComparison.OrdinalIgnoreCase)))
                throw new ArgumentException($"No claim scope named '{name}' is declared.", nameof(allowLists));
            lists[name] = list;
        }
        return new FluentAuthorizationPolicy(this, () => principal, timeProvider ?? TimeProvider.System, lists, readOnly);
    }

    private bool IsReadOnly(ClaimsPrincipal? principal) => principal is not null && _readOnlyClaims.Any(rule =>
        principal.FindAll(rule.ClaimName).Any(c => string.Equals(c.Value, rule.Value, StringComparison.OrdinalIgnoreCase)));

    private AuthorizationPredicate? Narrow(AuthorizationPredicate? predicate, ClaimsPrincipal? principal, EntityId entityId,
        IReadOnlyDictionary<string, IReadOnlyCollection<string>>? allowLists)
    {
        foreach (var scope in _claimScopes)
        {
            if (!_entities.TryGetValue(scope.EntityType, out var name) || EntityId.Create(name) != entityId) continue;
            var claimed = principal?.FindAll(scope.ClaimName).ToArray() ?? [];
            var fromClaim = claimed.Length == 0 ? null : claimed
                .SelectMany(c => c.Value.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
                .Distinct(StringComparer.Ordinal).ToArray();
            var fromHost = allowLists is not null && allowLists.TryGetValue(scope.ClaimName, out var list) ? list : null;
            // A claim that does not fit the scope member's type, or carries too many values, is not trusted to narrow:
            // it denies every row instead of being compared as text.
            var memberType = ScopeMemberType(scope.EntityType, scope.Member, scope.ClaimName);
            if (fromClaim is not null && (fromClaim.Length > scope.MaxValues || fromClaim.Any(v => !TryParseScopeValue(memberType, v, out _))))
            {
                var none = AuthorizationPredicate.Constant("false");
                predicate = predicate is null ? none : AuthorizationPredicate.And(predicate, none);
                continue;
            }
            var allowed = fromHost is null ? fromClaim
                : fromClaim is null ? fromHost.Distinct(StringComparer.Ordinal).ToArray()
                : fromHost.Intersect(fromClaim, StringComparer.Ordinal).ToArray();
            if (allowed is null) continue;

            AuthorizationPredicate? rows = null;
            foreach (var value in allowed)
            {
                var equals = AuthorizationPredicate.Equal(
                    AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("resource"), scope.Member),
                    AuthorizationPredicate.Constant(value));
                rows = rows is null ? equals : AuthorizationPredicate.Or(rows, equals);
            }
            rows ??= AuthorizationPredicate.Constant("false");
            predicate = predicate is null ? rows : AuthorizationPredicate.And(predicate, rows);
        }
        return predicate;
    }

    public IReadOnlyList<string> RootRoles(string entityName) => _roles
        .Where(pair => pair.Value.Any(rule => !rule.Nested && _entities.TryGetValue(rule.EntityType, out var name) && name == entityName))
        .Select(pair => pair.Key).ToArray();

    /// <summary>Explains which configured claim is absent or malformed for the principal's active roles.</summary>
    public string? MissingClaimError(ClaimsPrincipal? principal)
    {
        if (principal?.Identity?.IsAuthenticated != true) return null;
        foreach (var (role, rules) in _roles)
        {
            if (!principal.IsInRole(role)) continue;
            foreach (var member in rules.Where(rule => rule.Predicate is not null)
                         .SelectMany(rule => ContextMembers(rule.Predicate!)).Distinct(StringComparer.Ordinal))
            {
                var binding = _claims[member];
                if (!TryReadClaim(principal, binding, out _))
                    return $"A valid '{binding.ClaimName}' claim is required for role '{role}'.";
            }
        }
        return null;
    }

    /// <summary>Projects only configured, successfully parsed claims from an authenticated principal.</summary>
    public ExecutionContext CreateExecutionContext(ClaimsPrincipal? principal)
    {
        var values = new Dictionary<string, object?>(StringComparer.Ordinal);
        if (principal?.Identity?.IsAuthenticated == true)
        {
            foreach (var binding in _claims.Values)
                if (TryReadClaim(principal, binding, out var value))
                    values["user." + binding.Member] = value;
        }
        return new ExecutionContext(values);
    }

    /// <summary>Returns a policy bound to the current authenticated principal.</summary>
    /// <param name="principalAccessor">Supplies the authenticated principal for the current call.</param>
    /// <param name="timeProvider">Clock for capability lifetimes; null means <see cref="TimeProvider.System"/>.</param>
    public ISemanticAuthorizationPolicy CreatePolicy(Func<ClaimsPrincipal?> principalAccessor, TimeProvider? timeProvider = null) =>
        new FluentAuthorizationPolicy(this, principalAccessor ?? throw new ArgumentNullException(nameof(principalAccessor)),
            timeProvider ?? TimeProvider.System);

    private bool TryReadClaim(ClaimsPrincipal principal, AuthorizationClaimBinding binding, out object? value)
    {
        value = null;
        var raw = principal.FindFirst(binding.ClaimName)?.Value;
        if (raw is null) return false;
        var type = Nullable.GetUnderlyingType(binding.Type) ?? binding.Type;
        if (type == typeof(string)) { value = raw; return true; }
        if (type == typeof(int) && int.TryParse(raw, System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out var i)) { value = i; return true; }
        if (type == typeof(long) && long.TryParse(raw, System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out var l)) { value = l; return true; }
        if (type == typeof(Guid) && Guid.TryParse(raw, out var g)) { value = g; return true; }
        return false;
    }

    private AuthorizationPredicate? PredicateFor(ClaimsPrincipal? principal, EntityId entityId)
    {
        if (principal?.Identity?.IsAuthenticated != true) return null;
        var applicable = _roles.Where(pair => principal.IsInRole(pair.Key))
            .SelectMany(pair => pair.Value)
            .Where(rule => _entities.TryGetValue(rule.EntityType, out var name) && EntityId.Create(name) == entityId)
            .ToArray();
        if (applicable.Length == 0) return null;
        var conditionalRules = applicable.Where(rule => rule.Predicate is not null).ToArray();
        if (conditionalRules.Length == 0) return null;

        AuthorizationPredicate? combined = null;
        foreach (var rule in conditionalRules)
        {
            var requiredClaims = ContextMembers(rule.Predicate!).Distinct(StringComparer.Ordinal);
            if (requiredClaims.Any(member => !_claims.TryGetValue(member, out var claim) || !TryReadClaim(principal, claim, out _)))
            {
                // A missing or malformed claim must not turn a conditional grant into unrestricted access.
                var denied = AuthorizationPredicate.Constant("false");
                combined = combined is null ? denied : AuthorizationPredicate.And(combined, denied);
                continue;
            }
            // Role composition is least-privilege: a broad grant from one role must not erase
            // a row restriction declared by another role the same principal also holds.
            combined = combined is null ? rule.Predicate : AuthorizationPredicate.And(combined, rule.Predicate!);
        }
        return combined;
    }

    private static AuthorizationCapabilityCondition? ConditionFor(AuthorizationRuleDefinition rule, string capability) =>
        rule.CapabilityConditions?.FirstOrDefault(c => string.Equals(c.Name, capability, StringComparison.Ordinal));

    // Tolerated difference between the identity provider's clock and ours for an authentication time slightly in the future.
    private static readonly TimeSpan ClockSkew = TimeSpan.FromMinutes(1);

    /// <summary>Evidence and lifetime of a capability on one grant. Anything missing, malformed or stale fails closed.</summary>
    private bool ConditionsHold(ClaimsPrincipal? principal, AuthorizationRuleDefinition rule, string capability, DateTimeOffset now)
    {
        var condition = ConditionFor(rule, capability);
        if (condition is null) return true;
        if (principal?.Identity?.IsAuthenticated != true) return false;
        foreach (var requirement in condition.Evidence)
            if (!principal.Claims.Any(claim => string.Equals(claim.Type, requirement.ClaimName, StringComparison.Ordinal) &&
                                               (requirement.Value is null || string.Equals(claim.Value, requirement.Value, StringComparison.Ordinal)) &&
                                               EvidenceFormatError(requirement, claim.Value) is null))
                return false;
        if (condition.MaxAge is not { } maxAge) return true;
        if (!long.TryParse(principal.FindFirst(condition.AuthTimeClaim)?.Value, System.Globalization.NumberStyles.Integer,
                System.Globalization.CultureInfo.InvariantCulture, out var seconds)) return false;
        DateTimeOffset authenticatedAt;
        try { authenticatedAt = DateTimeOffset.FromUnixTimeSeconds(seconds); }
        catch (ArgumentOutOfRangeException) { return false; }
        var age = now - authenticatedAt;
        return age >= -ClockSkew && age <= maxAge;
    }

    /// <summary>
    /// The capability-specific row predicate across the grants that currently supply the capability. Grants are alternatives
    /// (OR); a grant without a capability predicate leaves the capability unrestricted by this layer. A grant whose predicate
    /// needs a claim the principal lacks contributes nothing.
    /// </summary>
    private AuthorizationPredicate? CapabilityPredicate(ClaimsPrincipal? principal, IEnumerable<AuthorizationRuleDefinition> grants, string capability)
    {
        AuthorizationPredicate? combined = null;
        foreach (var rule in grants)
        {
            var predicate = ConditionFor(rule, capability)?.Predicate;
            if (predicate is null) return null;
            if (principal is null || ContextMembers(predicate).Distinct(StringComparer.Ordinal)
                    .Any(member => !_claims.TryGetValue(member, out var claim) || !TryReadClaim(principal, claim, out _)))
                predicate = AuthorizationPredicate.Constant("false");
            combined = combined is null ? predicate : AuthorizationPredicate.Or(combined, predicate);
        }
        return combined;
    }

    private static IEnumerable<string> ContextMembers(AuthorizationPredicate node)
    {
        if (node.Kind == AuthorizationPredicateKind.MemberAccess && node.Left?.Kind == AuthorizationPredicateKind.ContextParameter && node.Name is not null)
            yield return node.Name;
        if (node.Left is not null)
            foreach (var member in ContextMembers(node.Left)) yield return member;
        if (node.Right is not null)
            foreach (var member in ContextMembers(node.Right)) yield return member;
    }

    private sealed class FluentAuthorizationPolicy(FoundgineAuthorizationModel model, Func<ClaimsPrincipal?> principalAccessor, TimeProvider timeProvider,
        IReadOnlyDictionary<string, IReadOnlyCollection<string>>? allowLists = null, bool readOnly = false) : IExplicitNamedOperationPolicy
    {
        private bool ReadOnly => readOnly || model.IsReadOnly(principalAccessor());
        private IEnumerable<AuthorizationRuleDefinition> Rules(EntityId id)
        {
            var principal = principalAccessor();
            if (principal?.Identity?.IsAuthenticated != true) return [];
            return model._roles.Where(pair => principal.IsInRole(pair.Key)).SelectMany(pair => pair.Value)
                .Where(rule => model._entities.TryGetValue(rule.EntityType, out var name) && EntityId.Create(name) == id);
        }
        // Entity access is also used while traversing nested relationships. Query-root access is
        // separately exposed through RootRoles and must be enforced by each protocol adapter.
        private static bool HasOperation(AuthorizationRuleDefinition rule, AuthorizationOperationIr operation) =>
            (rule.Operations ?? [AuthorizationOperationIr.Read]).Contains(operation);
        public bool CanAccessEntity(EntityId entityId) => Rules(entityId).Any(rule => HasOperation(rule, AuthorizationOperationIr.Read));
        public bool CanWriteEntity(EntityId entityId) => !ReadOnly && Rules(entityId).Any(rule =>
            HasOperation(rule, AuthorizationOperationIr.Create) || HasOperation(rule, AuthorizationOperationIr.Update) || HasOperation(rule, AuthorizationOperationIr.Delete));
        public bool CanAccessField(EntityId entityId, FieldId fieldId)
        {
            var grants = Rules(entityId).Where(rule => HasOperation(rule, AuthorizationOperationIr.Read)).ToArray();
            return grants.Length > 0 && grants.All(rule => SelectionAllows(entityId, fieldId, rule.FieldSelection) &&
                MemberAllowed(entityId, fieldId, rule.Fields, AuthorizationOperationIr.Read, false));
        }
        public bool CanMutateEntity(EntityId entityId, Core.Semantic.Planning.Mutation.MutationKind kind)
        {
            if (ReadOnly) return false;
            bool Granted(AuthorizationOperationIr operation) => Rules(entityId).Any(rule => HasOperation(rule, operation));
            return kind switch
            {
                Core.Semantic.Planning.Mutation.MutationKind.Create => Granted(AuthorizationOperationIr.Create),
                Core.Semantic.Planning.Mutation.MutationKind.Update => Granted(AuthorizationOperationIr.Update),
                Core.Semantic.Planning.Mutation.MutationKind.Delete => Granted(AuthorizationOperationIr.Delete),
                // An upsert may do either, so it needs both.
                Core.Semantic.Planning.Mutation.MutationKind.Upsert =>
                    Granted(AuthorizationOperationIr.Create) && Granted(AuthorizationOperationIr.Update),
                _ => false
            };
        }
        public bool CanWriteField(EntityId entityId, FieldId fieldId)
        {
            var grants = Rules(entityId).Where(rule => HasOperation(rule, AuthorizationOperationIr.Create) || HasOperation(rule, AuthorizationOperationIr.Update)).ToArray();
            return !ReadOnly && grants.Length > 0 && grants.All(rule => SelectionAllows(entityId, fieldId, rule.FieldSelection) &&
                (MemberAllowed(entityId, fieldId, rule.Fields, AuthorizationOperationIr.Create, false) || MemberAllowed(entityId, fieldId, rule.Fields, AuthorizationOperationIr.Update, false)));
        }
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId)
        {
            var grants = Rules(sourceEntityId).Where(rule => HasOperation(rule, AuthorizationOperationIr.Read)).ToArray();
            return grants.Length > 0 && grants.All(rule => MemberAllowed(sourceEntityId, relationshipId, rule.Relationships, AuthorizationOperationIr.Read, true));
        }
        public bool CanWriteRelationship(EntityId sourceEntityId, RelationshipId relationshipId)
        {
            var grants = Rules(sourceEntityId).Where(rule => HasOperation(rule, AuthorizationOperationIr.Create) || HasOperation(rule, AuthorizationOperationIr.Update)).ToArray();
            return !ReadOnly && grants.Length > 0 && grants.All(rule => MemberAllowed(sourceEntityId, relationshipId, rule.Relationships, AuthorizationOperationIr.Create, true) || MemberAllowed(sourceEntityId, relationshipId, rule.Relationships, AuthorizationOperationIr.Update, true));
        }
        public AuthorizationDecision GetEntityAccess(EntityId entityId, AuthorizationOperation operation) =>
            operation == AuthorizationOperation.Read
                ? (CanAccessEntity(entityId) ? AuthorizationDecision.Allowed : AuthorizationDecision.Denied)
                : (CanWriteEntity(entityId) ? AuthorizationDecision.Allowed : AuthorizationDecision.Denied);
        public AuthorizationDecision GetEntityAccess(EntityId entityId, AuthorizationOperation operation, AuthorizationOperationName? name)
        {
            var coarse = GetEntityAccess(entityId, operation);
            if (!coarse.IsAllowed || name is null) return coarse;
            var requiredOperation = operation == AuthorizationOperation.Read ? AuthorizationOperationIr.Read : (AuthorizationOperationIr?)null;
            var grants = Rules(entityId).Where(rule =>
                (requiredOperation is not null ? HasOperation(rule, requiredOperation.Value) :
                    HasOperation(rule, AuthorizationOperationIr.Create) || HasOperation(rule, AuthorizationOperationIr.Update) || HasOperation(rule, AuthorizationOperationIr.Delete)) &&
                rule.Capabilities is not null && rule.Capabilities.Contains(name.Value.Value, StringComparer.Ordinal)).ToArray();
            if (grants.Length == 0) return AuthorizationDecision.Denied;

            // Expiry and evidence are checked per granting role; any role whose conditions hold can supply the capability.
            var principal = principalAccessor();
            var now = timeProvider.GetUtcNow();
            var effective = grants.Where(rule => model.ConditionsHold(principal, rule, name.Value.Value, now)).ToArray();
            if (effective.Length == 0) return AuthorizationDecision.Denied;

            // A named capability never strips the row predicate attached to its entity grant.
            // This is important for capabilities such as customer.order.cancel: possessing the
            // name alone must not turn a customer-scoped grant into an unrestricted operation.
            // A capability-specific predicate narrows it further.
            // The claim scope and host allow-list that narrow reads narrow named operations too, so a
            // warehouse-scoped caller cannot run inventory.reconcile on another warehouse's lots.
            var entityPredicate = model.Narrow(model.PredicateFor(principal, entityId), principal, entityId, allowLists);
            var capabilityPredicate = model.CapabilityPredicate(principal, effective, name.Value.Value);
            var predicate = entityPredicate is null ? capabilityPredicate
                : capabilityPredicate is null ? entityPredicate
                : AuthorizationPredicate.And(entityPredicate, capabilityPredicate);
            return predicate is null ? AuthorizationDecision.Allowed : AuthorizationDecision.Conditional(predicate);
        }
        public AuthorizationPredicate? GetPredicate(EntityId entityId, AuthorizationOperation operation) =>
            // One entity grant covers reads and writes, so its row rule and claim scopes restrict both.
            model.Narrow(model.PredicateFor(principalAccessor(), entityId), principalAccessor(), entityId, allowLists);
        private bool SelectionAllows(EntityId entityId, FieldId fieldId, AuthorizationFieldSelectionIr? selection)
        {
            if (selection is null) return true;
            var entityName = model._entities.Values.FirstOrDefault(value => EntityId.Create(value) == entityId);
            if (entityName is null) return false;
            var excepted = selection.Except.Any(member => FieldId.Create(entityName, member) == fieldId);
            return (selection.Mode == AuthorizationFieldMode.IncludeAll) != excepted;
        }

        private bool MemberAllowed<TId>(EntityId entityId, TId id, IReadOnlyList<AuthorizationMemberGrantIr>? grants,
            AuthorizationOperationIr operation, bool relationship) where TId : struct
        {
            if (grants is null || grants.Count == 0) return true; // compatibility: entity grants remain broad unless member grants narrow them.
            // Member grants narrow per operation family: a write-only grant (FieldWrite) must not make every other
            // field unreadable, and a read-only grant (FieldRead) must not narrow writes.
            var writeFamily = operation is AuthorizationOperationIr.Create or AuthorizationOperationIr.Update;
            if (!grants.Any(grant => grant.Operations.Any(op => writeFamily
                    ? op is AuthorizationOperationIr.Create or AuthorizationOperationIr.Update
                    : op == operation)))
                return true;
            var entityName = model._entities.Values.FirstOrDefault(value => EntityId.Create(value) == entityId);
            if (entityName is null) return false;
            if (relationship)
            {
                var requested = (RelationshipId)(object)id;
                return grants.Any(grant => grant.Operations.Contains(operation) && RelationshipId.Create(entityName, grant.Member) == requested);
            }
            var requestedField = (FieldId)(object)id;
            return grants.Any(grant => grant.Operations.Contains(operation) && FieldId.Create(entityName, grant.Member) == requestedField);
        }
    }

    // A misspelled excluded field would silently stay visible, so every named member must exist on the entity.
    private static void ValidateSelectionMembers(AuthorizationFieldSelectionIr? selection, Type entityType, List<string> errors, string role)
    {
        foreach (var member in selection?.Except ?? [])
            if (entityType.GetProperty(member) is null && entityType.GetField(member) is null)
                errors.Add($"Role '{role}', entity '{entityType.Name}': field selection member '{member}' does not exist.");
    }

    private static bool HasResourceMember(AuthorizationPredicate node) =>
        (node.Kind == AuthorizationPredicateKind.MemberAccess && node.Left?.Kind == AuthorizationPredicateKind.ResourceParameter) ||
        (node.Left is not null && HasResourceMember(node.Left)) ||
        (node.Right is not null && HasResourceMember(node.Right));

    private static void ValidatePredicateMembers(AuthorizationPredicate node, Type actorType, Type entityType, List<string> errors, string role)
    {
        if (node.Kind == AuthorizationPredicateKind.MemberAccess)
        {
            var owner = node.Left?.Kind switch
            {
                AuthorizationPredicateKind.ContextParameter => actorType,
                AuthorizationPredicateKind.ResourceParameter => entityType,
                _ => null
            };
            if (owner is null)
            {
                errors.Add($"Role '{role}': nested member paths are not supported in row predicates.");
            }
            else if (owner.GetProperty(node.Name!) is null && owner.GetField(node.Name!) is null)
            {
                errors.Add($"Role '{role}': member '{node.Name}' does not exist on '{owner.Name}'.");
            }
        }
        if (node.Left is not null) ValidatePredicateMembers(node.Left, actorType, entityType, errors, role);
        if (node.Right is not null) ValidatePredicateMembers(node.Right, actorType, entityType, errors, role);
    }

    private static void ValidateRule(string role, AuthorizationRuleDefinition rule, Type actorType,
        IReadOnlyDictionary<Type, string> entities, IReadOnlyDictionary<string, AuthorizationClaimBinding> claims, List<string> errors)
    {
        if (!entities.ContainsKey(rule.EntityType)) errors.Add($"Role '{role}' references unconfigured semantic entity '{rule.EntityType.Name}'.");
        if (rule.Error is not null) errors.Add($"Role '{role}', entity '{rule.EntityType.Name}': {rule.Error}");
        ValidateSelectionMembers(rule.FieldSelection, rule.EntityType, errors, role);
        if (rule.Predicate is not null)
            ValidateRowPredicate(role, rule.EntityType, rule.Predicate, actorType, claims, errors);
        foreach (var condition in rule.CapabilityConditions ?? Array.Empty<AuthorizationCapabilityCondition>())
        {
            if (condition.Error is not null)
                errors.Add($"Role '{role}', entity '{rule.EntityType.Name}', capability '{condition.Name}': {condition.Error}");
            if (condition.Predicate is not null)
                ValidateRowPredicate(role, rule.EntityType, condition.Predicate, actorType, claims, errors);
        }
    }

    private static void ValidateRowPredicate(string role, Type entityType, AuthorizationPredicate predicate, Type actorType,
        IReadOnlyDictionary<string, AuthorizationClaimBinding> claims, List<string> errors)
    {
        if (!HasResourceMember(predicate))
            errors.Add($"Role '{role}', entity '{entityType.Name}': a row predicate must reference at least one direct entity member.");
        ValidatePredicateMembers(predicate, actorType, entityType, errors, role);
        foreach (var member in ContextMembers(predicate))
            if (!claims.ContainsKey(member)) errors.Add($"Role '{role}', entity '{entityType.Name}': actor member '{member}' has no Claim(...) binding.");
    }

    private static void ThrowIfInvalid(List<string> errors)
    {
        if (errors.Count != 0) throw new InvalidOperationException("Foundgine authorization configuration is invalid:" + Environment.NewLine + string.Join(Environment.NewLine, errors.Select(error => " - " + error)));
    }

    internal static FoundgineAuthorizationModel Compile(FoundgineConfigurationContext context)
    {
        var definition = context.Feature<AuthorizationDefinition>() ?? throw new InvalidOperationException("No Authorization<TActor>(...) declaration exists on this model.");
        var errors = new List<string>();
        var entities = new Dictionary<Type, string>();
        foreach (var (type, model) in context.Models)
            entities[type] = model.EntityName ?? type.Name;
        foreach (var map in context.Maps)
            if (!entities.ContainsKey(map.ModelType)) entities[map.ModelType] = map.ModelType.Name;
        var integrationRelationships = context.IntegrationMetadata
            .SelectMany(metadata => metadata.Models)
            .GroupBy(model => model.Name, StringComparer.Ordinal)
            .ToDictionary(group => group.Key,
                group => group.SelectMany(model => model.Relationships).Select(relationship => relationship.Name)
                    .ToHashSet(StringComparer.Ordinal), StringComparer.Ordinal);

        foreach (var binding in definition.Claims.Values)
        {
            var type = Nullable.GetUnderlyingType(binding.Type) ?? binding.Type;
            if (type != typeof(string) && type != typeof(int) && type != typeof(long) && type != typeof(Guid))
                errors.Add($"Claim '{binding.ClaimName}' bound to {definition.ActorType.Name}.{binding.Member} has unsupported type '{type.Name}'.");
        }

        var roles = new Dictionary<string, AuthorizationRuleDefinition[]>(StringComparer.Ordinal);
        foreach (var (role, rules) in definition.Roles)
        {
            foreach (var rule in rules)
            {
                ValidateRule(role, rule, definition.ActorType, entities, definition.Claims, errors);
                var entityName = entities.TryGetValue(rule.EntityType, out var configuredName)
                    ? configuredName
                    : rule.EntityType.Name;
                var declaredRelationships = new HashSet<string>(StringComparer.Ordinal);
                if (context.Models.TryGetValue(rule.EntityType, out var semantic))
                    foreach (var relationship in semantic.Relationships)
                    {
                        declaredRelationships.Add(relationship.Name ?? relationship.Member);
                        declaredRelationships.Add(relationship.Member);
                    }
                if (integrationRelationships.TryGetValue(entityName, out var yamlRelationships))
                    declaredRelationships.UnionWith(yamlRelationships);
                foreach (var member in rule.FieldSelection?.Except ?? [])
                    if (declaredRelationships.Contains(member))
                        errors.Add($"Role '{role}', entity '{rule.EntityType.Name}': '{member}' is a relationship; field selection applies to fields only.");
                foreach (var relationshipGrant in rule.Relationships ?? Array.Empty<AuthorizationMemberGrantIr>())
                    if (!declaredRelationships.Contains(relationshipGrant.Member))
                        errors.Add($"Role '{role}', entity '{rule.EntityType.Name}': relationship grant '{relationshipGrant.Member}' is not declared by the semantic or YAML model.");
            }
            roles.Add(role, rules.ToArray());
        }
        ThrowIfInvalid(errors);
        var compiled = new FoundgineAuthorizationModel(definition.Claims, roles, entities);
        foreach (var scope in definition.ClaimScopes)
            compiled = compiled.WithClaimScope(scope.EntityType, scope.ClaimName, scope.Member, scope.MaxValues);
        foreach (var rule in definition.ReadOnlyClaims)
            compiled = compiled.WithReadOnlyWhen(rule.ClaimName, rule.Value);
        return compiled;
    }
}
