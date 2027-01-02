using Foundgine.Core.Semantic.Authorization;
using Foundgine.SupplyChain.Advanced.Yaml.Authorization;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics;

/// <summary>
/// Application-owned additions to the generated authorization facade. Keep custom conveniences in a separate
/// partial declaration so regenerated code remains disposable and the generated policy remains the source of truth.
/// </summary>
public static partial class SupplyChainAuthorization
{
    /// <summary>Creates a read-only policy while preserving validated client claims and server-side warehouse limits.</summary>
    public static ISemanticAuthorizationPolicy CreateReadOnly(
        string tenantId,
        SupplyChainRole role,
        IReadOnlyDictionary<string, string>? claims = null,
        IReadOnlyCollection<string>? warehouseIds = null) =>
        Create(tenantId, role, claims, warehouseIds, readOnly: true);
}
