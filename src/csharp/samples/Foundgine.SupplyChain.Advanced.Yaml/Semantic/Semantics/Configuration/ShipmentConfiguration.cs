using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Shipment"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class ShipmentConfiguration
{
    public static FoundgineModelBuilder ConfigureShipment(this FoundgineModelBuilder model) => model
        .Persistence<Shipment>(p => p.ToTable("shipments"))
        .IdentityMap<Shipment>();
}
