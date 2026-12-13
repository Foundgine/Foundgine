using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;
using Foundgine.SupplyChain.Advanced.Semantics.Configuration;

namespace Foundgine.SupplyChain.Advanced.Semantics;

/// <summary>
/// Single registration point for the Supply Chain model. YAML owns semantic contracts and authorization;
/// generated typed metadata adapters project dimensions/events/alias thresholds, while entity configuration files
/// retain persistence mappings and identity maps. This class composes connections and the shared policy. <c>Build()</c> validates the whole set and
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

        // Typed semantic metadata (dimensions, event markers and alias thresholds) is generated from model YAML.
        model.ConfigureSupplyChainSemanticMetadata();

        // Relationships to physical keys
        model.Configure<SupplyChainConnections>();

        // Model-to-entity connections with field maps and authorization
        model.Configure<SupplyChainModelConnections>();

        // Shared role grants, actor claims, claim scopes, field/relationship grants and capability evidence
        // are generated from codegen/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml. Host-side claim validation remains in the partial adapter.
        model.ConfigureSupplyChainAuthorization();

        // YAML is authoritative for entity aliases, direct semantic relationships and field-level semantic contracts.
        // The generated typed adapter supplies dimensions, event markers and alias thresholds; handwritten host
        // configuration remains responsible for physical persistence mappings, CLR identity maps and traversals.
        var yaml = SupplyChainYamlConfiguration.Compile(Version);
        model.SemanticOverlay(overlay => overlay.Overlay(yaml.SemanticModel));
        model.RegisterIntegrationMetadata(yaml.IntegrationMetadata);
    }
}

/// <summary>Trusted actor data projected from the authenticated host identity.</summary>
public sealed record SupplyChainActor(string TenantId);
