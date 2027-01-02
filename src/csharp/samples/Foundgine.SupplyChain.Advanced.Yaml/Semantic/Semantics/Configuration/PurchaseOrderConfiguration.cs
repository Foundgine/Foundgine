using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="PurchaseOrder"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class PurchaseOrderConfiguration
{
    public static FoundgineModelBuilder ConfigurePurchaseOrder(this FoundgineModelBuilder model) => model
        .Persistence<PurchaseOrder>(p =>
        {
            p.ToTable("purchase_orders");
            p.HasIndex(x => x.SupplierId);
            p.HasIndex(x => x.WarehouseId);
        })
        .IdentityMap<PurchaseOrder>();
}
