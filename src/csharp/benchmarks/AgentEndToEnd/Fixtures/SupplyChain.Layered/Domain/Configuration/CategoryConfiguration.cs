using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Category"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CategoryConfiguration
{
    public static FoundgineModelBuilder ConfigureCategory(this FoundgineModelBuilder model) => model
        .Persistence<CategoryERP>(p =>
        {
            p.ToTable("categories").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("category_id");
            p.Property(x => x.Name).HasColumnName("category_name");
        })
        .Configure<ConventionEntityMap<Category, CategoryERP>>();
}
