package com.foundgine.samples.supplychain.model;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.semantic.configuration.FieldNaming;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.domain.Domain.*;

/** Single registration point for the starter's Foundgine model; {@link #build()} yields the metadata registry. */
public final class SupplyChainFoundgineModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        // PascalCase field vocabulary for every semantic model.
        model.hasFieldNaming(FieldNaming.PASCAL_CASE);

        // One chain per entity: semantics, storage and the identity map (domain types double as storage types).
        SupplierConfiguration.configureSupplier(model);
        WarehouseConfiguration.configureWarehouse(model);
        ProductConfiguration.configureProduct(model);

        // Authoritative declarative role contract. SupplyChainPolicy compiles this model and applies only
        // caller-derived warehouse allow-list and read-only restrictions at runtime.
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
