using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Extensions.GraphQL.Http;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;

namespace Foundgine.Shop;

/// <summary>Shop's GraphQL rules; the HTTP endpoint itself lives in Foundgine.Extensions.GraphQL.</summary>
public static class ShopGraphQL
{
    public static void Configure(GraphQLHttpEndpointOptions o, FoundgineAuthorizationModel authorization)
    {
        o.QueryRootRoles["customer"] = authorization.RootRoles("Customer").ToArray();
        o.QueryRootRoles["order"] = authorization.RootRoles("Order").ToArray();
        o.QueryRootRoles["product"] = authorization.RootRoles("Product").ToArray();
        o.QueryRootRoles["orderLine"] = authorization.RootRoles("OrderLine").ToArray();
        o.Authorize = ctx => authorization.MissingClaimError(ctx.User) is { } error
            ? new GraphQLAdapterError("FORBIDDEN", error, Category: "FORBIDDEN")
            : null;
    }
}
