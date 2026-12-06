using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Supplier"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class SupplierConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplier(this FoundgineModelBuilder model) => model
        .Persistence<SupplierERP>(p =>
        {
            p.ToTable("suppliers").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("supplier_id");
            p.Property(x => x.Name).HasColumnName("supplier_name");
            p.Property(x => x.Email).HasColumnName("email");
        })
        .Configure<ConventionEntityMap<Supplier, SupplierERP>>();
}
