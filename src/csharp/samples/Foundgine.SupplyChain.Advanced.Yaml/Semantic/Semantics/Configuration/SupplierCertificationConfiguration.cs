using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="SupplierCertification"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class SupplierCertificationConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplierCertification(this FoundgineModelBuilder model) => model
        .Persistence<SupplierCertification>(p =>
        {
            p.ToTable("supplier_certifications");
            p.HasIndex(x => x.SupplierId);
        })
        .IdentityMap<SupplierCertification>();
}
