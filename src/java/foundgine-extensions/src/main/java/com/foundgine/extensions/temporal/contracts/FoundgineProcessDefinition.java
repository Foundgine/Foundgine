package com.foundgine.extensions.temporal.contracts;

import java.util.List;

/** Server-side definition compiled from a grounded plan; clients never submit executable steps. */
public record FoundgineProcessDefinition(String name, List<FoundgineProcessStep> steps,
        List<FoundgineDomainMetadataStatus> expectedDomainMetadata,
        FoundgineFederatedWorkflowContext federation) {
    public FoundgineProcessDefinition {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Process name is required.");
        steps = List.copyOf(steps);
        expectedDomainMetadata = List.copyOf(expectedDomainMetadata == null ? List.of() : expectedDomainMetadata);
    }
    public FoundgineProcessDefinition(String name, List<FoundgineProcessStep> steps) {
        this(name, steps, List.of(), null);
    }
    public FoundgineProcessDefinition(String name, List<FoundgineProcessStep> steps,
            List<FoundgineDomainMetadataStatus> expectedDomainMetadata) {
        this(name, steps, expectedDomainMetadata, null);
    }
}
