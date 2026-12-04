using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Advanced.Semantics;

namespace Foundgine.SupplyChain.Advanced.Authorization;

public enum SupplyChainRole
{
    Customer,
    Analyst,
    WarehouseOperator,
    SupplyChainManager
}

/// <summary>
/// Runtime adapter for the fluent authorization declaration in SupplyChainModel.
/// Static role grants live in the model; this class only projects trusted identity
/// and applies validated request-specific restrictions that can narrow those grants.
/// </summary>
public static class SupplyChainAuthorization
{
    private static readonly FoundgineAuthorizationModel FluentModel = new SupplyChainModel().BuildAuthorization();

    /// <summary>
    /// Creates the sample policy from the canonical fluent declaration in SupplyChainModel.
    /// Claims are accepted here only after the sample's host-side claim validator has approved them.
    /// An omitted warehouse scope means no additional warehouse narrowing; a supplied collection is
    /// an allow-list and an empty collection denies every warehouse-scoped row.
    /// </summary>
    public static ISemanticAuthorizationPolicy Create(
        string tenantId,
        SupplyChainRole role,
        IReadOnlyDictionary<string, string>? claims = null) =>
        Create(tenantId, role, claims, warehouseIds: null);

    public static ISemanticAuthorizationPolicy Create(
        string tenantId,
        SupplyChainRole role,
        IReadOnlyDictionary<string, string>? claims,
        IReadOnlyCollection<string>? warehouseIds)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(tenantId);
        var acceptedClaims = claims ?? new Dictionary<string, string>();
        var principal = CreatePrincipal(tenantId, role, acceptedClaims);
        var inner = FluentModel.CreatePolicy(() => principal);
        var claimScope = acceptedClaims.TryGetValue("warehouse", out var warehouse)
            ? warehouse.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
                .Distinct(StringComparer.Ordinal).ToArray()
            : null;
        var scope = warehouseIds is null
            ? claimScope
            : claimScope is null
                ? warehouseIds.Distinct(StringComparer.Ordinal).ToArray()
                : warehouseIds.Intersect(claimScope, StringComparer.Ordinal).Distinct(StringComparer.Ordinal).ToArray();
        var readOnly = acceptedClaims.TryGetValue("scope", out var value) &&
                       value.Equals("read-only", StringComparison.OrdinalIgnoreCase);
        return new FluentPolicyAdapter(inner, readOnly, scope);
    }

    /// <summary>Read-only policy used by the canonical read-intent pipeline.</summary>
    public static ISemanticAuthorizationPolicy CreateReadPolicy(string tenantId, SupplyChainRole role)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(tenantId);
        var principal = CreatePrincipal(tenantId, role, new Dictionary<string, string>());
        return new FluentPolicyAdapter(FluentModel.CreatePolicy(() => principal), readOnly: true, warehouseIds: null);
    }

    private static ClaimsPrincipal CreatePrincipal(
        string tenantId, SupplyChainRole role, IReadOnlyDictionary<string, string> claims)
    {
        var values = new List<Claim>
        {
            new("tenant_id", tenantId),
            new(ClaimTypes.Role, role.ToString())
        };
        values.AddRange(claims
            .Where(pair => !pair.Key.Equals("tenant_id", StringComparison.OrdinalIgnoreCase) &&
                           !pair.Key.Equals("role", StringComparison.OrdinalIgnoreCase) &&
                           !pair.Key.Equals(ClaimTypes.Role, StringComparison.OrdinalIgnoreCase))
            .Select(pair => new Claim(pair.Key, pair.Value)));
        return new ClaimsPrincipal(new ClaimsIdentity(values, "Foundgine.Sample", ClaimTypes.Name, ClaimTypes.Role));
    }

    /// <summary>Authorization addresses semantic names, never generated numeric metadata IDs.</summary>
    public static class FieldIds
    {
        public static FieldId SupplierRiskScore => SupplyChainSemanticModel.Field("Supplier", "RiskScore");
        public static FieldId InventoryOnHand => SupplyChainSemanticModel.Field("InventoryLot", "OnHand");
        public static FieldId InventoryReserved => SupplyChainSemanticModel.Field("InventoryLot", "Reserved");
        public static FieldId InventoryQuarantined => SupplyChainSemanticModel.Field("InventoryLot", "Quarantined");
    }

    public static class RelationshipIds
    {
        public static RelationshipId SupplierCertifications => SupplyChainSemanticModel.Relationship("Supplier", "certifications");
        public static RelationshipId SupplierIncidents => SupplyChainSemanticModel.Relationship("Supplier", "incidents");
        public static RelationshipId WarehouseInventory => SupplyChainSemanticModel.Relationship("Warehouse", "inventory");
    }

    /// <summary>
    /// Runtime-only narrowing for validated optional warehouse scopes and read-only actors. All role,
    /// entity, field, relationship and named-capability decisions come from the fluent model.
    /// This adapter can only remove permissions; it never adds a grant.
    /// </summary>
    private sealed class FluentPolicyAdapter(
        ISemanticAuthorizationPolicy inner,
        bool readOnly,
        IReadOnlyCollection<string>? warehouseIds) : ISemanticAuthorizationPolicy
    {
        public bool CanAccessEntity(EntityId id) => inner.CanAccessEntity(id);
        public bool CanAccessField(EntityId id, FieldId field) => inner.CanAccessField(id, field);
        public bool CanAccessRelationship(EntityId id, RelationshipId relationship) => inner.CanAccessRelationship(id, relationship);
        public bool CanWriteEntity(EntityId id) => !readOnly && inner.CanWriteEntity(id);
        public bool CanWriteField(EntityId id, FieldId field) => !readOnly && inner.CanWriteField(id, field);
        public bool CanWriteRelationship(EntityId id, RelationshipId relationship) => !readOnly && inner.CanWriteRelationship(id, relationship);

        public AuthorizationPredicate? GetPredicate(EntityId id, AuthorizationOperation operation)
        {
            var predicate = inner.GetPredicate(id, operation);
            if (operation != AuthorizationOperation.Read || warehouseIds is null ||
                (id != SupplyChainSemanticModel.Warehouse && id != SupplyChainSemanticModel.InventoryLot))
                return predicate;

            if (warehouseIds.Count == 0)
                return predicate is null
                    ? AuthorizationPredicate.Constant("false")
                    : AuthorizationPredicate.And(predicate, AuthorizationPredicate.Constant("false"));

            var member = id == SupplyChainSemanticModel.Warehouse ? "Id" : "WarehouseId";
            AuthorizationPredicate? scope = null;
            foreach (var warehouseId in warehouseIds.Distinct(StringComparer.Ordinal))
            {
                var equals = AuthorizationPredicate.Equal(
                    AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("resource"), member),
                    AuthorizationPredicate.Constant(warehouseId));
                scope = scope is null ? equals : AuthorizationPredicate.Or(scope, equals);
            }
            return predicate is null ? scope : AuthorizationPredicate.And(predicate, scope!);
        }

        public AuthorizationDecision GetEntityAccess(EntityId id, AuthorizationOperation operation) =>
            operation == AuthorizationOperation.Write && readOnly
                ? AuthorizationDecision.Denied
                : inner.GetEntityAccess(id, operation);

        public AuthorizationDecision GetEntityAccess(
            EntityId id, AuthorizationOperation operation, AuthorizationOperationName? name) =>
            operation == AuthorizationOperation.Write && readOnly
                ? AuthorizationDecision.Denied
                : inner.GetEntityAccess(id, operation, name);
    }
}
