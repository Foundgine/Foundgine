package com.foundgine.core.semantic.metadata;

import java.util.List;
import java.util.Map;

/** Provider-neutral integration metadata compiled from declarative configuration. */
public record IntegrationMetadata(
        String domainName,
        String domainVersion,
        String configurationFingerprint,
        List<DatabaseSourceMetadata> databaseSources,
        List<ApiSourceMetadata> apiSources,
        List<ApiDomainMetadata> apiDomains,
        List<IntegrationOperationMetadata> operations,
        List<MappingMetadata> mappings,
        List<ModelContractMetadata> models,
        List<AuthenticationMetadata> authentication) {
    public IntegrationMetadata(String domainName, String domainVersion, String configurationFingerprint,
            List<DatabaseSourceMetadata> databaseSources, List<ApiSourceMetadata> apiSources,
            List<ApiDomainMetadata> apiDomains, List<IntegrationOperationMetadata> operations) {
        this(domainName, domainVersion, configurationFingerprint, databaseSources, apiSources, apiDomains, operations, List.of());
    }
    public IntegrationMetadata(String domainName, String domainVersion, String configurationFingerprint,
            List<DatabaseSourceMetadata> databaseSources, List<ApiSourceMetadata> apiSources,
            List<ApiDomainMetadata> apiDomains, List<IntegrationOperationMetadata> operations,
            List<MappingMetadata> mappings) {
        this(domainName, domainVersion, configurationFingerprint, databaseSources, apiSources, apiDomains, operations,
                mappings, List.of(), List.of());
    }
    public IntegrationMetadata {
        databaseSources = List.copyOf(databaseSources);
        apiSources = List.copyOf(apiSources);
        apiDomains = List.copyOf(apiDomains);
        operations = List.copyOf(operations);
        mappings = List.copyOf(mappings);
        models = List.copyOf(models);
        authentication = List.copyOf(authentication);
    }

    /** Selected model contract: property types, relationship join keys and declared read requirements. */
    public record ModelContractMetadata(String name, String version, List<PropertyMetadata> properties,
            List<RelationshipMetadata> relationships, List<String> readRequiredClaims, boolean tenantRequired,
            List<String> policyRefs) {
        public ModelContractMetadata {
            properties = List.copyOf(properties);
            relationships = List.copyOf(relationships);
            readRequiredClaims = List.copyOf(readRequiredClaims);
            policyRefs = List.copyOf(policyRefs);
        }
    }
    public record PropertyMetadata(String name, String type, boolean nullable) {}
    public record RelationshipMetadata(String name, String target, boolean many, String sourceProperty, String targetProperty) {}
    /** Host-owned lookup key only; never credential material. */
    public record AuthenticationMetadata(String id, String type, String credentialRef) {}

    public record MappingMetadata(String id, String kind, String source, String target, String transformRef, boolean required) {}

    public record DatabaseSourceMetadata(String modelName, String modelVersion, String connectionRef,
            String schema, String table, List<String> key, Map<String, String> propertyMappings) {
        public DatabaseSourceMetadata { key = List.copyOf(key); propertyMappings = Map.copyOf(propertyMappings); }
    }
    public record ApiSourceMetadata(String modelName, String modelVersion, String domainRef,
            List<String> endpointRefs, String authenticationRef) {
        public ApiSourceMetadata { endpointRefs = List.copyOf(endpointRefs); }
    }
    public record ApiDomainMetadata(String id, String baseUrlRef, String authenticationRef, List<ApiEndpointMetadata> endpoints) {
        public ApiDomainMetadata { endpoints = List.copyOf(endpoints); }
    }
    public record ApiEndpointMetadata(String id, String method, String path, Map<String, String> query,
            Map<String, String> headers, String requestContract, String responseContract,
            String timeout, String idempotencyKey, RetryPolicyMetadata retry) {
        public ApiEndpointMetadata { query = Map.copyOf(query); headers = Map.copyOf(headers); }
    }
    public record RetryPolicyMetadata(Integer maxAttempts, String initialDelay, String maxDelay, List<String> retryOn) {
        public RetryPolicyMetadata { retryOn = List.copyOf(retryOn); }
    }
    public record IntegrationOperationMetadata(String modelName, String modelVersion, String id, String type,
            String endpointRef, List<String> hookRefs, String inputContract, String outputContract,
            List<String> requiredClaims, String timeout, String idempotencyKey, RetryPolicyMetadata retry) {
        public IntegrationOperationMetadata { hookRefs = List.copyOf(hookRefs); requiredClaims = List.copyOf(requiredClaims); }
    }
}
