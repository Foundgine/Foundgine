package com.foundgine.extensions.temporal.contracts;

import java.util.List;

/** Immutable provenance from the compiled intent plan; it is never inferred by the Temporal host. */
public record FoundgineGroundedStepContext(String domain, String kind, String capability, String version,
        String businessService, List<String> dependsOn, List<String> capabilities, List<String> requiredClaims,
        String metadataFingerprint) {
    public FoundgineGroundedStepContext {
        if (domain == null || domain.isBlank() || kind == null || kind.isBlank()
                || capability == null || capability.isBlank() || version == null || version.isBlank()
                || metadataFingerprint == null || metadataFingerprint.isBlank())
            throw new IllegalArgumentException("Grounded step provenance is incomplete.");
        dependsOn = List.copyOf(dependsOn == null ? List.of() : dependsOn);
        capabilities = List.copyOf(capabilities == null ? List.of() : capabilities);
        requiredClaims = List.copyOf(requiredClaims == null ? List.of() : requiredClaims);
    }
}
