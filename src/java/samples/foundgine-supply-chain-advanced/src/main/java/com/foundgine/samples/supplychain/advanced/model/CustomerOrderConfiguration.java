package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link CustomerOrder}: semantic relationships, persistence and the model-to-storage map. */
final class CustomerOrderConfiguration {
    private CustomerOrderConfiguration() {}

    static FoundgineModelRegistrar configureCustomerOrder(FoundgineModelRegistrar model) {
        return model
                .semantic(CustomerOrder.class, s -> s.hasMany("lines", CustomerOrderLine.class))
                .persistence(CustomerOrder.class, p -> {
                    p.toTable("CustomerOrder");
                    p.hasKey(CustomerOrder::id);
                })
                .identityMap(CustomerOrder.class);
    }
}
