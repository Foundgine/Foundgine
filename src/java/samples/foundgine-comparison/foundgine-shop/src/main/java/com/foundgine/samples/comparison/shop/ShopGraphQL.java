package com.foundgine.samples.comparison.shop;

import com.foundgine.extensions.graphql.GraphQLAdapterError;
import com.foundgine.extensions.graphql.GraphQLAdapterErrorCode;
import com.foundgine.extensions.graphql.http.GraphQLHttpHandler;
import com.foundgine.extensions.graphql.http.GraphQLHttpHandler.Options;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import java.util.Map;
import java.util.Set;

/** Shop's GraphQL rules; the HTTP handler itself lives in foundgine-extensions. */
final class ShopGraphQL {
    private ShopGraphQL() {}

    static void configure(Options o, FoundgineAuthorizationModel authorization) {
        o.queryRootRoles.put("customer", Set.copyOf(authorization.rootRoles("Customer")));
        o.queryRootRoles.put("order", Set.copyOf(authorization.rootRoles("Order")));
        o.queryRootRoles.put("product", Set.copyOf(authorization.rootRoles("Product")));
        o.queryRootRoles.put("orderLine", Set.copyOf(authorization.rootRoles("OrderLine")));
        o.authorize = ctx -> authorization.missingClaimError(identity(ctx.user())) == null
                ? null
                : new GraphQLAdapterError(GraphQLAdapterErrorCode.FORBIDDEN,
                        authorization.missingClaimError(identity(ctx.user())), null, GraphQLAdapterErrorCode.FORBIDDEN);
    }

    static AuthorizationIdentity identity(GraphQLHttpHandler.Principal principal) {
        return principal == null
                ? new AuthorizationIdentity(false, Set.of(), Map.of())
                : new AuthorizationIdentity(true, principal.roles(), principal.claims());
    }
}
