using Foundgine.Core.Semantic.Configuration;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="CatalogProduct"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CatalogProductConfiguration
{
    public static FoundgineModelBuilder ConfigureCatalogProduct(this FoundgineModelBuilder model) => model
        .Semantic<CatalogProduct>(s =>
        {
            s.HasRelationship(x => x.Supplier).To<Supplier>();
            s.HasRelationship(x => x.Category).To<Category>();
            s.HasRelationship(x => x.InventoryPositions).To<InventoryPosition>();
        })
        .Persistence<CatalogProduct>(p =>
        {
            p.ToTable("products");
            p.Property(x => x.Id).HasColumnName("product_id");
            p.Property(x => x.Name).HasColumnName("product_name");
            p.Property(x => x.Sku).HasColumnName("sku");
            p.Property(x => x.UnitPrice).HasColumnName("unit_price");
            p.Property(x => x.SupplierId).HasColumnName("supplier_id");
            p.Property(x => x.CategoryId).HasColumnName("category_id");
        })
        .Configure<IdentityEntityMap<CatalogProduct>>();
}
