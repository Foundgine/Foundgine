package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link Company}: semantic relationships, persistence and the model-to-storage map. */
final class CompanyConfiguration {
    private CompanyConfiguration() {}

    static FoundgineModelRegistrar configureCompany(FoundgineModelRegistrar model) {
        return model
                .semantic(Company.class, s -> s.hasDimension(Company::tenantId).as("tenant"))
                .persistence(Company.class, p -> {
                    p.toTable("Company");
                    p.hasKey(Company::id);
                })
                .identityMap(Company.class);
    }
}
