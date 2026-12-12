using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;

namespace {{Namespace}}.Api.Authorization;

/// <summary>
/// Placeholder policy that denies every read and write. Foundgine's default policy allows everything, so this keeps the
/// workspace closed until you replace it with a real policy (the YAML names one: policyRef "same-tenant").
/// This file is yours; `foundgine generate` never overwrites it.
/// </summary>
public sealed class DenyAllAuthorizationPolicy : ISemanticAuthorizationPolicy
{
    public bool CanAccessEntity(EntityId entityId) => false;
    public bool CanAccessField(EntityId entityId, FieldId fieldId) => false;
    public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => false;
    // Write access is already denied by the interface defaults.
}
