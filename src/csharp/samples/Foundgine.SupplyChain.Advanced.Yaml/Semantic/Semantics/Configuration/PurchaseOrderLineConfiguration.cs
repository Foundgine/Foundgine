using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="PurchaseOrderLine"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class PurchaseOrderLineConfiguration
{
    public static FoundgineModelBuilder ConfigurePurchaseOrderLine(this FoundgineModelBuilder model) => model
        .Persistence<PurchaseOrderLine>(p =>
        {
            p.ToTable("purchase_order_lines");
            p.HasIndex(x => x.ProductId);
        })
        .IdentityMap<PurchaseOrderLine>();
}
