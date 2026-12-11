package com.foundgine.extensions.temporal.contracts;

import java.util.List;

public record FoundgineProcessStatus(String process, String state, String currentStep, List<String> completedSteps,
        List<String> compensatedSteps, String pendingApprovalStep, String failure, List<FoundgineDomainMetadataStatus> domainMetadata) {
    public FoundgineProcessStatus {
        completedSteps = List.copyOf(completedSteps);
        compensatedSteps = List.copyOf(compensatedSteps);
        domainMetadata = List.copyOf(domainMetadata == null ? List.of() : domainMetadata);
    }
    public FoundgineProcessStatus(String process, String state, String currentStep, List<String> completedSteps,
            List<String> compensatedSteps, String pendingApprovalStep, String failure) {
        this(process, state, currentStep, completedSteps, compensatedSteps, pendingApprovalStep, failure, List.of());
    }
}
