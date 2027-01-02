package com.foundgine.samples.supplychain.advanced.yaml.model;

import com.foundgine.core.semantic.configuration.FoundgineModelConnectionBuilder;
import com.foundgine.core.semantic.configuration.FoundgineModelConnectionConfiguration;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.domain.DomainModels.PurchaseOrder;
import com.foundgine.samples.supplychain.advanced.yaml.domain.DomainModels.Supplier;

/**
 * Model-to-entity connections: what a model may visit, how members correspond, and who may follow
 * the connection. A purchase order reaches its supplier through {@code supplierId}, and only a
 * caller from the same tenant as the supplier may follow it.
 */
final class SupplyChainModelConnections extends FoundgineModelConnectionConfiguration<PurchaseOrder> {
    @Override
    public void configure(FoundgineModelConnectionBuilder<PurchaseOrder> connections) {
        connections
                .hasConnection("supplier", Supplier.class)
                .maps(PurchaseOrder::supplierId, Supplier::id)
                .authorize(
                        Authorization.Context.class,
                        "SameTenantSupplier",
                        a -> a.context(Authorization.Context::tenantId).eq(a.resource(Supplier::tenantId)));
    }
}
