package com.foundgine.runtime.configuration;

import java.util.List;
import java.util.Map;

/** Normalized, host-neutral DB/API integration declarations selected from YAML v1. */
public record FoundgineYamlIntegrationPlan(
        String domainName,
        String domainVersion,
        String configurationFingerprint,
        List<DatabaseSource> databaseSources,
        List<ApiSource> apiSources,
        List<ApiDomain> apiDomains,
        List<OperationBinding> operations,
        List<Mapping> mappings) {
    public FoundgineYamlIntegrationPlan(String domainName, String domainVersion, String configurationFingerprint,
            List<DatabaseSource> databaseSources, List<ApiSource> apiSources, List<ApiDomain> apiDomains,
            List<OperationBinding> operations) {
        this(domainName, domainVersion, configurationFingerprint, databaseSources, apiSources, apiDomains, operations, List.of());
    }
    public FoundgineYamlIntegrationPlan {
        databaseSources = List.copyOf(databaseSources);
        apiSources = List.copyOf(apiSources);
        apiDomains = List.copyOf(apiDomains);
        operations = List.copyOf(operations);
        mappings = List.copyOf(mappings);
    }

    public record Mapping(String id, String kind, String source, String target, String transformRef, boolean required) {}

    public record DatabaseSource(String modelName, String modelVersion, String connectionRef,
            String schema, String table, List<String> key, Map<String, String> propertyMappings) {
        public DatabaseSource { key = List.copyOf(key); propertyMappings = Map.copyOf(propertyMappings); }
    }
    public record ApiSource(String modelName, String modelVersion, String domainRef,
            List<String> endpointRefs, String authenticationRef) {
        public ApiSource { endpointRefs = List.copyOf(endpointRefs); }
    }
    public record ApiDomain(String id, String baseUrlRef, String authenticationRef, List<HttpEndpoint> endpoints) {
        public ApiDomain { endpoints = List.copyOf(endpoints); }
    }
    public record HttpEndpoint(String id, String method, String path, Map<String, String> query,
            Map<String, String> headers, String requestContract, String responseContract,
            String timeout, String idempotencyKey, RetryPolicy retry) {
        public HttpEndpoint { query = Map.copyOf(query); headers = Map.copyOf(headers); }
    }
    public record RetryPolicy(Integer maxAttempts, String initialDelay, String maxDelay, List<String> retryOn) {
        public RetryPolicy { retryOn = List.copyOf(retryOn); }
    }
    public record OperationBinding(String modelName, String modelVersion, String id, String type,
            String endpointRef, List<String> hookRefs, String inputContract, String outputContract,
            List<String> requiredClaims, String timeout, String idempotencyKey, RetryPolicy retry) {
        public OperationBinding { hookRefs = List.copyOf(hookRefs); requiredClaims = List.copyOf(requiredClaims); }
    }
}
