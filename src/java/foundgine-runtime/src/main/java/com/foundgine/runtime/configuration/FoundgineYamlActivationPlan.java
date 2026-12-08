package com.foundgine.runtime.configuration;

import java.util.List;
import java.util.Map;

/** Validated, host-neutral instructions for activating YAML-declared integrations. */
public record FoundgineYamlActivationPlan(
        String domainName, String domainVersion, String configurationFingerprint,
        List<ModelBinding> models, List<ServiceRequirement> services,
        List<AuthenticationRequirement> authentication, List<EndpointRequirement> endpoints, List<HookRequirement> hooks) {
    public FoundgineYamlActivationPlan {
        models = List.copyOf(models);
        services = List.copyOf(services);
        authentication = List.copyOf(authentication);
        endpoints = List.copyOf(endpoints);
        hooks = List.copyOf(hooks);
    }

    public record ModelBinding(String name, String version, String classification,
            DatabaseBinding database, ApiBinding api) {}
    public record DatabaseBinding(String connectionRef, String schema, String table,
            List<String> key, Map<String, String> propertyMappings) {
        public DatabaseBinding { key = List.copyOf(key); propertyMappings = Map.copyOf(propertyMappings); }
    }
    public record ApiBinding(String domainRef, List<String> endpointRefs, String authenticationRef) {
        public ApiBinding { endpointRefs = List.copyOf(endpointRefs); }
    }
    public record ServiceRequirement(String id, String kind, String contract, String contractVersion) {}
    public record AuthenticationRequirement(String id, String type, String credentialRef) {}
    public record EndpointRequirement(String domainId, String id, String method, String path) {}
    public record HookRequirement(String modelName, String modelVersion, String id, String type, String serviceRef, String endpointRef, String workflowRef) {}
}
