package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link SupplierCertification}: semantic relationships, persistence and the model-to-storage map. */
final class SupplierCertificationConfiguration {
    private SupplierCertificationConfiguration() {}

    static FoundgineModelRegistrar configureSupplierCertification(FoundgineModelRegistrar model) {
        return model
                .persistence(SupplierCertification.class, p -> {
                    p.toTable("SupplierCertification");
                    p.hasKey(SupplierCertification::id);
                })
                .identityMap(SupplierCertification.class);
    }
}
