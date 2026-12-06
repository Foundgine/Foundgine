using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Shipment"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ShipmentConfiguration
{
    public static FoundgineModelBuilder ConfigureShipment(this FoundgineModelBuilder model) => model
        .Persistence<Shipment>(p => p.ToTable("shipments"))
        .Configure<FoundgineIdentityEntityMap<Shipment>>();
}
