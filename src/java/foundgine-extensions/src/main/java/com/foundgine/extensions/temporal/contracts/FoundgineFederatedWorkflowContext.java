package com.foundgine.extensions.temporal.contracts;

import java.util.List;

/** Snapshot of one workflow declaration selected from the shared compiled federation plan. */
public record FoundgineFederatedWorkflowContext(String name, String version, String intentName,
        String intentDescription, String subjectIdentity, String subjectDomain, String subjectCapability,
        List<String> domains, String executionMode, String combine, int maxSteps, String outputEntity,
        List<FoundgineFederatedOutputField> outputFields, List<FoundgineFederatedIdentityAnchor> identityAnchors) {
    public FoundgineFederatedWorkflowContext {
        domains = List.copyOf(domains);
        outputFields = List.copyOf(outputFields);
        identityAnchors = List.copyOf(identityAnchors);
    }
}
