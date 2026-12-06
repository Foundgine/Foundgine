using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="PurchaseOrderLine"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class PurchaseOrderLineConfiguration
{
    public static FoundgineModelBuilder ConfigurePurchaseOrderLine(this FoundgineModelBuilder model) => model
        .Semantic<PurchaseOrderLine>(s => s.HasRelationship(x => x.PurchaseOrder).To<PurchaseOrder>().Named("purchaseOrder"))
        .Persistence<PurchaseOrderLine>(p =>
        {
            p.ToTable("purchase_order_lines");
            p.HasIndex(x => x.ProductId);
        })
        .Configure<FoundgineIdentityEntityMap<PurchaseOrderLine>>();
}
