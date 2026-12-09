package com.foundgine.runtime.configuration;

import java.util.List;

/** Compiled federation ownership joined to existing generic integration/source bindings. */
public record FoundgineYamlFederationExecutionPlan(
        String configurationFingerprint,
        FoundgineYamlFederationPlan federation,
        List<DomainBinding> domains,
        FoundgineYamlIntegrationPlan integrations) {
    public FoundgineYamlFederationExecutionPlan { domains = List.copyOf(domains); }
    public record DomainBinding(String id, List<ModelBinding> models) {
        public DomainBinding { models = List.copyOf(models); }
    }
    public record ModelBinding(String name, String version, String sourceKind) {}
}
