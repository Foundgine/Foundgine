using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Supplier"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class SupplierConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplier(this FoundgineModelBuilder model) => model
        .Semantic<Supplier>(s =>
        {
            s.HasAlias("Vendor", 95);
            s.HasAlias("Seller", 90);
            s.HasMinimumWeight(80);
            s.HasDimension(x => x.Country).As("country");
            s.HasDimension(x => x.TenantId).As("tenant");
            s.Property(x => x.Country).HasAlias("State", 85);
            s.Property(x => x.Name).HasAlias("TradingName", 80);
            s.HasRelationship(x => x.Certifications).To<SupplierCertification>().Named("certifications");
            s.HasRelationship(x => x.Incidents).To<ComplianceIncident>().Named("incidents");
            s.HasRelationship(x => x.PurchaseOrders).To<PurchaseOrder>().Named("purchaseOrders");
        })
        .Persistence<Supplier>(p =>
        {
            p.ToTable("suppliers");
            p.Property(x => x.Name).HasMaxLength(200).IsRequired();
            p.HasIndex(x => x.Country);
        })
        .Configure<FoundgineIdentityEntityMap<Supplier>>();
}
