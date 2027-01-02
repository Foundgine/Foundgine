using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Loads YAML-owned semantic fields, aliases, relationships, authorization contract and source inventory.</summary>
internal sealed record SupplyChainYamlContract(SemanticModel SemanticModel, IntegrationMetadata IntegrationMetadata);

internal static class SupplyChainYamlConfiguration
{
    private static readonly IReadOnlyDictionary<string, Type> HostPropertyTypes = new Dictionary<string, Type>(StringComparer.OrdinalIgnoreCase)
    {
        ["Company.Id"] = typeof(CompanyId),
        ["BusinessUnit.Id"] = typeof(BusinessUnitId),
        ["Warehouse.Id"] = typeof(WarehouseId),
        ["Supplier.Id"] = typeof(SupplierId),
        ["SupplierSite.Id"] = typeof(SupplierSiteId),
        ["SupplierCertification.Id"] = typeof(CertificationId),
        ["Product.Id"] = typeof(ProductId),
        ["ProductComponent.ParentProductId"] = typeof(ProductId),
        ["PurchaseOrder.Id"] = typeof(PurchaseOrderId),
        ["PurchaseOrderLine.Id"] = typeof(PurchaseOrderLineId),
        ["Shipment.Id"] = typeof(ShipmentId),
        ["InventoryLot.Id"] = typeof(InventoryLotId),
        ["CustomerOrder.Id"] = typeof(CustomerOrderId),
        ["CustomerOrderLine.Id"] = typeof(CustomerOrderLineId),
        ["InventoryMovement.Id"] = typeof(int),
        ["ProductionOutput.Id"] = typeof(int),
        ["ComplianceIncident.Id"] = typeof(int),
        ["InventoryMovement.OccurredAt"] = typeof(DateTimeOffset),
        ["ComplianceIncident.OccurredOn"] = typeof(DateOnly),
        ["PurchaseOrder.ExpectedArrival"] = typeof(DateOnly)
    };

    public static SupplyChainYamlContract Compile(int productVersion)
    {
        if (productVersion is not (1 or 2))
            throw new ArgumentOutOfRangeException(nameof(productVersion), productVersion, "Supported Product contract versions are 1 and 2.");
        var compilation = FoundgineYamlConfigurationCompiler.CompileEmbedded(
            typeof(SupplyChainYamlConfiguration).Assembly, "Foundgine.SupplyChain.Advanced.Yaml.Configuration.", "advanced.yaml");
        var selectedVersions = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        {
            ["Product"] = $"v{productVersion}"
        };
        var integration = FoundgineYamlIntegrationCompiler.CompileMetadata(compilation, selectedVersions);
        var semantic = FoundgineYamlSemanticModelCompiler.Compile(compilation, selectedVersions, HostPropertyTypes);
        return new SupplyChainYamlContract(semantic, integration);
    }
}
