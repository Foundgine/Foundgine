using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain;

/// <summary>
/// The layered supply-chain Foundgine model. Everything about one entity (semantic relationships, ERP table and
/// columns, model-to-row map) lives in <c>Configuration/&lt;Entity&gt;Configuration.cs</c>; this class lists the
/// entities and the relationship connections. Order does not matter.
/// <code>MetadataRegistry registry = new SupplyChainModel().Build();</code>
/// This replaces the attribute declarations ([FoundgineModel], [FoundgineEntity], [FoundgineField],
/// [FoundgineRelationship], [FoundgineModelEntityMap]) and the source-generated metadata they produced.
/// </summary>
public sealed class SupplyChainModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model
            .ConfigureCustomer()
            .ConfigureSalesOrder()
            .ConfigureSalesOrderLine()
            .ConfigureCatalogProduct()
            .ConfigureSupplier()
            .ConfigureCategory()
            .ConfigureInventoryPosition()
            .ConfigureWarehouse()
            .ConfigureShipment()
            .ConfigureCarrier();

        // Relationship -> foreign key
        model.Configure<SupplyChainConnections>();
    }
}
