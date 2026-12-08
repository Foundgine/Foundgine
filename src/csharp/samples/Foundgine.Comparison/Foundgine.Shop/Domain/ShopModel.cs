using Foundgine.Core.Semantic.Configuration;
using Foundgine.Shop.Domain.Configuration;

namespace Foundgine.Shop.Domain;

/// <summary>
/// Registers the Shop sample's per-entity semantic and persistence configurations. Each configuration class owns
/// one concern for one entity; this root only composes them and declares the identity maps.
/// </summary>
public sealed class ShopModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Configure<OrderSemanticConfiguration>()
            .Configure<OrderLineSemanticConfiguration>()
            .Configure<CustomerPersistenceConfiguration>()
            .Configure<ProductPersistenceConfiguration>()
            .Configure<OrderPersistenceConfiguration>()
            .Configure<OrderLinePersistenceConfiguration>()
            .IdentityMap<Customer>()
            .IdentityMap<Product>()
            .IdentityMap<Order>()
            .IdentityMap<OrderLine>();
    }
}
