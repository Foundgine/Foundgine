package com.foundgine.runtime.configuration;

import java.util.List;

/** Provider-neutral compiled federation declarations. Contains no domain runtime or caller credentials. */
public record FoundgineYamlFederationPlan(
        String configurationFingerprint,
        List<Domain> domains,
        List<FederatedIdentity> identities,
        List<FederatedRelationship> relationships,
        List<FederatedWorkflow> workflows) {
    public FoundgineYamlFederationPlan {
        domains = List.copyOf(domains);
        identities = List.copyOf(identities);
        relationships = List.copyOf(relationships);
        workflows = List.copyOf(workflows);
    }
    public record Domain(String id, List<ModelReference> models) {
        public Domain { models = List.copyOf(models); }
    }
    public record ModelReference(String name, String version) {}
    public record FederatedIdentity(String name, String canonical, String owner, List<IdentityAnchor> anchors) {
        public FederatedIdentity { anchors = List.copyOf(anchors); }
    }
    public record IdentityAnchor(String domain, String model, String version, String property) {}
    public record FederatedRelationship(String name, String identity, String domain, String model, String version, String cardinality) {}
    public record FederatedWorkflow(String name, String version, String intentName, String intentDescription,
            String subjectIdentity, String subjectDomain, String subjectCapability, List<String> domains,
            String executionMode, String combine, int maxSteps, String outputEntity, List<OutputField> outputFields) {
        public FederatedWorkflow { domains = List.copyOf(domains); outputFields = List.copyOf(outputFields); }
    }
    public record OutputField(String name, String from) {}
}

