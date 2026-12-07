package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link ProductComponent}: semantic relationships, persistence and the model-to-storage map. */
final class ProductComponentConfiguration {
    private ProductComponentConfiguration() {}

    static FoundgineModelRegistrar configureProductComponent(FoundgineModelRegistrar model) {
        return model
                .semantic(ProductComponent.class, s -> {
                    s.hasOne("componentProduct", Product.class)
                            .withMany("usedInComponents");
                })
                .persistence(ProductComponent.class, p -> {
                    p.toTable("ProductComponent");
                    p.hasKey(ProductComponent::parentProductId);
                })
                .identityMap(ProductComponent.class);
    }
}
