package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link CustomerOrderLine}: semantic relationships, persistence and the model-to-storage map. */
final class CustomerOrderLineConfiguration {
    private CustomerOrderLineConfiguration() {}

    static FoundgineModelRegistrar configureCustomerOrderLine(FoundgineModelRegistrar model) {
        return model
                .persistence(CustomerOrderLine.class, p -> {
                    p.toTable("CustomerOrderLine");
                    p.hasKey(CustomerOrderLine::id);
                })
                .identityMap(CustomerOrderLine.class);
    }
}
