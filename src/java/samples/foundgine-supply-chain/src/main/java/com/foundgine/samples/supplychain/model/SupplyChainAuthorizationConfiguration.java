package com.foundgine.samples.supplychain.model;

import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.samples.supplychain.domain.Domain.*;

/** Shared role grants and trusted actor claim declaration for the Supply Chain starter. */
final class SupplyChainAuthorizationConfiguration {
    private SupplyChainAuthorizationConfiguration() {}

    static void configure(FoundgineModelRegistrar model) {
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .claim(AuthorizationActor::tenantId, "tenant_id")
                .role("CUSTOMER")
                    .read(Product.class);
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .role("ANALYST")
                    .readWhere(Supplier.class, AuthorizationActor::tenantId, Supplier::tenantId)
                    .readWhere(Warehouse.class, AuthorizationActor::tenantId, Warehouse::tenantId)
                    .read(Product.class);
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .role("WAREHOUSE_OPERATOR")
                    .readWhere(Supplier.class, AuthorizationActor::tenantId, Supplier::tenantId)
                    .readWhere(Warehouse.class, AuthorizationActor::tenantId, Warehouse::tenantId)
                    .read(Product.class)
                    .update(Warehouse.class)
                    .fieldWrite(Warehouse.class, Warehouse::name)
                    .fields(Supplier.class, f -> f.exclude(Supplier::riskScore));
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .role("SUPPLY_CHAIN_MANAGER")
                    .readWhere(Supplier.class, AuthorizationActor::tenantId, Supplier::tenantId)
                    .readWhere(Warehouse.class, AuthorizationActor::tenantId, Warehouse::tenantId)
                    .read(Product.class)
                    .update(Warehouse.class)
                    .fieldWrite(Warehouse.class, Warehouse::name);
    }
}

/** Trusted tenant claim projected from the authenticated host identity. */
record AuthorizationActor(String tenantId) {}
