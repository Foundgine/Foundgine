package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link ComplianceIncident}: semantic relationships, persistence and the model-to-storage map. */
final class ComplianceIncidentConfiguration {
    private ComplianceIncidentConfiguration() {}

    static FoundgineModelRegistrar configureComplianceIncident(FoundgineModelRegistrar model) {
        return model
                .semantic(ComplianceIncident.class, s -> s.isEvent(ComplianceIncident::occurredOn))
                .persistence(ComplianceIncident.class, p -> {
                    p.toTable("ComplianceIncident");
                    p.hasKey(ComplianceIncident::id);
                })
                .identityMap(ComplianceIncident.class);
    }
}
