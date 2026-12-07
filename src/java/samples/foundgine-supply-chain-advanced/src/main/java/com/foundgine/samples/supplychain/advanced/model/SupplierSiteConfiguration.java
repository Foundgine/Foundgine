package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link SupplierSite}: semantic relationships, persistence and the model-to-storage map. */
final class SupplierSiteConfiguration {
    private SupplierSiteConfiguration() {}

    static FoundgineModelRegistrar configureSupplierSite(FoundgineModelRegistrar model) {
        return model
                .semantic(SupplierSite.class, s -> s.hasDimension(SupplierSite::country).as("country"))
                .persistence(SupplierSite.class, p -> {
                    p.toTable("SupplierSite");
                    p.hasKey(SupplierSite::id);
                })
                .identityMap(SupplierSite.class);
    }
}
