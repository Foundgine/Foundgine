package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link BusinessUnit}: semantic relationships, persistence and the model-to-storage map. */
final class BusinessUnitConfiguration {
    private BusinessUnitConfiguration() {}

    static FoundgineModelRegistrar configureBusinessUnit(FoundgineModelRegistrar model) {
        return model
                .semantic(BusinessUnit.class, s -> s.hasDimension(BusinessUnit::companyId).as("company"))
                .persistence(BusinessUnit.class, p -> {
                    p.toTable("BusinessUnit");
                    p.hasKey(BusinessUnit::id);
                    p.hasIndex(BusinessUnit::companyId);
                })
                .identityMap(BusinessUnit.class);
    }
}
