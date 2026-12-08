using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization.Generation;

namespace Foundgine.Runtime.Authorization;

/// <summary>
/// One named capability as one role grant declares it. A role with several grants of the same capability on an
/// entity lists each grant, because any grant whose conditions hold can supply the capability.
/// </summary>
/// <param name="Name">The capability name, for example <c>inventory.reconcile</c>.</param>
/// <param name="Operations">The operations of the grant that supplies it.</param>
/// <param name="EvidenceClaims">Claim names that must be present when the capability is used.</param>
/// <param name="MaxAge">Maximum age of the authentication time, or null when no recent authentication is required.</param>
/// <param name="HasRowPredicate">True when the capability adds a row predicate to the entity grant.</param>
public sealed record CapabilityPermission(
    string Name,
    IReadOnlyList<AuthorizationOperationIr> Operations,
    IReadOnlyList<string> EvidenceClaims,
    TimeSpan? MaxAge,
    bool HasRowPredicate);

/// <summary>
/// What one role may do with one entity. Field and relationship answers come from the same policy that enforces
/// access, so they cannot drift from it. Row predicates, claims, claim scopes and read-only rules are not part of
/// this view: it describes the role's grants, not a particular caller.
/// </summary>
public sealed class EntityPermissions
{
    private readonly ISemanticAuthorizationPolicy _policy;
    private readonly EntityId _entityId;

    internal EntityPermissions(string entity, bool nestedOnly, IReadOnlyList<AuthorizationOperationIr> operations,
        IReadOnlyList<CapabilityPermission> capabilities, ISemanticAuthorizationPolicy policy)
    {
        Entity = entity;
        NestedOnly = nestedOnly;
        Operations = operations;
        Capabilities = capabilities;
        _policy = policy;
        _entityId = EntityId.Create(entity);
    }

    /// <summary>The semantic entity name.</summary>
    public string Entity { get; }

    /// <summary>True when every grant is for reaching the entity through a relationship, not as a query root.</summary>
    public bool NestedOnly { get; }

    /// <summary>The operations the role's grants on this entity allow.</summary>
    public IReadOnlyList<AuthorizationOperationIr> Operations { get; }

    /// <summary>The named capabilities declared on this entity, one item per declaring grant.</summary>
    public IReadOnlyList<CapabilityPermission> Capabilities { get; }

    public bool CanRead => _policy.CanAccessEntity(_entityId);
    public bool CanWrite => _policy.CanWriteEntity(_entityId);

    /// <summary>Whether the role can read the field. A member the entity does not have is allowed or denied by the grants' field selection alone.</summary>
    public bool CanReadField(string member) => _policy.CanAccessField(_entityId, FieldId.Create(Entity, member));

    public bool CanWriteField(string member) => _policy.CanWriteField(_entityId, FieldId.Create(Entity, member));

    public bool CanReadRelationship(string name) => _policy.CanAccessRelationship(_entityId, RelationshipId.Create(Entity, name));

    public bool CanWriteRelationship(string name) => _policy.CanWriteRelationship(_entityId, RelationshipId.Create(Entity, name));

    /// <summary>Whether a grant declares the named capability, whatever evidence it needs.</summary>
    public bool Declares(string capability) => Capabilities.Any(c => string.Equals(c.Name, capability, StringComparison.Ordinal));
}

/// <summary>What a role may do, entity by entity. Created by <see cref="FoundgineAuthorizationModel.DescribeRole"/>.</summary>
public sealed class RolePermissions
{
    private readonly IReadOnlyDictionary<string, EntityPermissions> _entities;

    internal RolePermissions(string role, IReadOnlyList<EntityPermissions> entities)
    {
        Role = role;
        Entities = entities;
        _entities = entities.ToDictionary(e => e.Entity, StringComparer.Ordinal);
    }

    public string Role { get; }

    /// <summary>Every entity the role has at least one grant on, ordered by name.</summary>
    public IReadOnlyList<EntityPermissions> Entities { get; }

    public IEnumerable<EntityPermissions> ReadableEntities => Entities.Where(e => e.CanRead);
    public IEnumerable<EntityPermissions> WritableEntities => Entities.Where(e => e.CanWrite);

    /// <summary>The role's grants on an entity, or null when it has none.</summary>
    public EntityPermissions? Find(string entity) => _entities.GetValueOrDefault(entity);

    /// <summary>The role's grants on an entity. Throws when it has none, so a misspelled name fails a test loudly.</summary>
    public EntityPermissions Entity(string entity) => Find(entity)
        ?? throw new KeyNotFoundException($"Role '{Role}' has no grant on entity '{entity}'.");
}
