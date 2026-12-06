using Foundgine.Core.Semantic.Configuration;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Carrier"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CarrierConfiguration
{
    public static FoundgineModelBuilder ConfigureCarrier(this FoundgineModelBuilder model) => model
        .Persistence<Carrier>(p =>
        {
            p.ToTable("carriers");
            p.Property(x => x.Id).HasColumnName("carrier_id");
            p.Property(x => x.Name).HasColumnName("carrier_name");
        })
        .Configure<IdentityEntityMap<Carrier>>();
}
