package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link ProductionOutput}: semantic relationships, persistence and the model-to-storage map. */
final class ProductionOutputConfiguration {
    private ProductionOutputConfiguration() {}

    static FoundgineModelRegistrar configureProductionOutput(FoundgineModelRegistrar model) {
        return model
                .semantic(ProductionOutput.class, s -> s.isEvent())
                .persistence(ProductionOutput.class, p -> {
                    p.toTable("ProductionOutput");
                    p.hasKey(ProductionOutput::id);
                })
                .identityMap(ProductionOutput.class);
    }
}
