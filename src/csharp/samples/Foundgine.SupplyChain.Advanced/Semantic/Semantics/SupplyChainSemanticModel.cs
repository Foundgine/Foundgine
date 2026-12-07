using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic;

namespace Foundgine.SupplyChain.Advanced.Semantics;

/// <summary>
/// Application semantic configuration for the Supply Chain showcase.
/// Structural entities, fields, identities and direct relationships come from
/// the fluent <see cref="SupplyChainModel"/> configuration. The Product and ProductComponent overlay
/// (aliases, constraints, capabilities, relationships) is declared in the same fluent configuration, while this layer adds the
/// application-level logical traversals that metadata cannot infer.
/// </summary>
public static class SupplyChainSemanticModel
{
    public static IMetadataCatalog Metadata { get; } = new SupplyChainModel().Build();
    public static SemanticModel Model { get; } = Build();

    public static EntityId Product => Entity("Product");
    public static EntityId Component => Entity("ProductComponent");
    public static EntityId Supplier => Entity("Supplier");
    public static EntityId Shipment => Entity("Shipment");
    public static EntityId InventoryLot => Entity("InventoryLot");
    public static EntityId Warehouse => Entity("Warehouse");
    public static EntityId BusinessUnit => Entity("BusinessUnit");
    public static EntityId CustomerOrder => Entity("CustomerOrder");
    public static EntityId CustomerOrderLine => Entity("CustomerOrderLine");
    public static EntityId PurchaseOrder => Entity("PurchaseOrder");
    public static EntityId PurchaseOrderLine => Entity("PurchaseOrderLine");
    public static EntityId Certification => Entity("SupplierCertification");
    public static EntityId ComplianceIncident => Entity("ComplianceIncident");

    /// <summary>The contract the running application serves: version 1.</summary>
    public static SemanticModel Build() => Build(1);

    /// <summary>
    /// The model of the given Product contract version (1 or 2). The structure is shared; only the Product overlay
    /// differs (see <c>ProductConfiguration</c>). Register each version under its own label with
    /// <c>options.AddModel("v1", ..., isDefault: true)</c> / <c>AddModel("v2", ...)</c>.
    /// </summary>
    public static SemanticModel Build(int version)
    {
        // Version 1 reuses the shared metadata; any other value goes through SupplyChainModel, which rejects
        // unsupported versions with ArgumentOutOfRangeException.
        IMetadataCatalog metadata;
        if (version == 1)
            metadata = Metadata;
        else
            metadata = new SupplyChainModel(version).Build();

        return metadata.FromMetadata()
            // The Product / ProductComponent overlay is declared in the fluent model (Configuration/Product*Configuration.cs)
            // and applied by FromMetadata(); the hand-written SemanticModelBuilder equivalent lives only in Tests/Manual/ManualSupplyChainSemanticModel.cs, as a test reference.
            .Traversal("Product", "shipments", "purchaseOrderLines", "purchaseOrder", "shipments")
            .Traversal("Product", "supplierIncidents", "purchaseOrderLines", "purchaseOrder", "supplier", "incidents")
            .Build();
    }

    public static FieldId Field(string entityName, string fieldName) =>
        Model.Get(Entity(entityName)).Fields.Single(field =>
            string.Equals(field.Name, fieldName, StringComparison.OrdinalIgnoreCase)).Id;

    public static RelationshipId Relationship(string entityName, string relationshipName) =>
        Model.Get(Entity(entityName)).Relationships.Single(relationship =>
            string.Equals(relationship.Name, relationshipName, StringComparison.OrdinalIgnoreCase)).Id;

    private static EntityId Entity(string entityName) =>
        Metadata.Entities.Single(entity =>
            string.Equals(entity.Name, entityName, StringComparison.OrdinalIgnoreCase)).EntityId;
}
