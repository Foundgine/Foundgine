using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;

namespace Foundgine.Shop.Domain;

/// <summary>Compile-time input for the generated Shop authorization declaration.</summary>
public sealed class ShopAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Authorization<ShopActor>(auth =>
        {
            auth.Claim(x => x.CustomerId, "customer_id");
            auth.Role("customer")
                .Read<Customer>((actor, customer) => actor.CustomerId == customer.Id)
                .Read<Order>((actor, order) => actor.CustomerId == order.CustomerId)
                .ReadNested<OrderLine>()
                .Read<Product>();
            auth.Role("manager")
                .Read<Customer>()
                .Read<Order>()
                .Read<OrderLine>()
                .Read<Product>();
        });
    }
}

/// <summary>Trusted actor values projected from validated authentication claims.</summary>
public sealed record ShopActor(int CustomerId);
