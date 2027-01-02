using Foundgine.Runtime.Authorization.Claims;
using Foundgine.SupplyChain.Advanced.Yaml.Authorization;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Host-side claim validation layered over authorization rules generated from authorization.yaml.</summary>
/// <remarks>Role grants, row filters, field and relationship permissions, claim scopes and named capabilities are YAML-owned.</remarks>
public static partial class SupplyChainAuthorizationConfiguration
{
    // The claim schema is derived from the generated authorization model after model composition.
    // Lazy construction avoids compiling the model while its Configure method is still running.
    private static readonly Lazy<ClaimSchema> ClientClaimsSchema = new(BuildClientClaims);

    /// <summary>The validated client-claim contract derived from the YAML-generated Supply Chain authorization model.</summary>
    public static ClaimSchema ClientClaims => ClientClaimsSchema.Value;

}
