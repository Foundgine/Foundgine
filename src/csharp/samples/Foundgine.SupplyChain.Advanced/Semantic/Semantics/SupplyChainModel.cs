using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;
using Foundgine.SupplyChain.Advanced.Semantics.Configuration;

namespace Foundgine.SupplyChain.Advanced.Semantics;

/// <summary>
/// Single registration point for the Supply Chain model. Each entity's semantic configuration, persistence
/// configuration, entity-specific authorization and identity entity map live in <c>Configuration/&lt;Entity&gt;Configuration.cs</c>;
/// this class composes the entities, connections and shared authorization configuration. <c>Build()</c> validates the whole set and
/// produces the metadata registry the rest of the sample consumes.
/// </summary>
[FoundgineGeneratedFacade]
public sealed class SupplyChainModel(int version = 1) : FoundgineModel
{
    /// <summary>The contract version this model builds (1 or 2). Register each as its own labelled model.</summary>
    public int Version { get; } = version is 1 or 2
        ? version
        : throw new ArgumentOutOfRangeException(nameof(version), version, "Supported Supply Chain contract versions are 1 and 2.");

    public override void Configure(FoundgineModelBuilder model)
    {
        model
            .ConfigureCompany()
            .ConfigureBusinessUnit()
            .ConfigureWarehouse()
            .ConfigureSupplier()
            .ConfigureSupplierSite()
            .ConfigureSupplierCertification()
            .ConfigureProduct(Version)
            .ConfigureProductComponent()
            .ConfigurePurchaseOrder()
            .ConfigurePurchaseOrderLine()
            .ConfigureShipment()
            .ConfigureInventoryLot()
            .ConfigureCustomerOrder()
            .ConfigureCustomerOrderLine()
            .ConfigureInventoryMovement()
            .ConfigureProductionOutput()
            .ConfigureComplianceIncident();

        // Relationships to physical keys
        model.Configure<SupplyChainConnections>();

        // Model-to-entity connections with field maps and authorization
        model.Configure<SupplyChainModelConnections>();

        // Shared role grants and actor claims are composed from fluent configuration. Entity scope claims
        // are declared beside their entities. The generated facade is derived from the complete configuration.
        model.ConfigureSupplyChainAuthorization();

        // YAML is authoritative for entity aliases and direct semantic relationships. The fluent
        // declarations above remain responsible for host authorization, field constraints/capabilities,
        // physical persistence mappings and CLR identity maps.
        var yaml = SupplyChainYamlConfiguration.Compile(Version);
        model.SemanticOverlay(overlay => overlay.Overlay(yaml.SemanticModel));
        model.RegisterIntegrationMetadata(yaml.IntegrationMetadata);
    }
}

/// <summary>Trusted actor data projected from the authenticated host identity.</summary>
public sealed record SupplyChainActor(string TenantId);
