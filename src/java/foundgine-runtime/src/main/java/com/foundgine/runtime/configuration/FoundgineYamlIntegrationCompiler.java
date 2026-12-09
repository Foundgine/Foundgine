package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/**
 * Compiles selected YAML source declarations into normalized DB/API descriptors.
 * Connection strings, base URLs, credentials, clients and providers remain host-owned.
 */
public final class FoundgineYamlIntegrationCompiler {
    private FoundgineYamlIntegrationCompiler() {}

    public static FoundgineYamlIntegrationPlan compile(
            FoundgineYamlCompilation compilation, Map<String, String> selectedVersions) {
        Objects.requireNonNull(compilation, "compilation");
        FoundgineYamlActivationPlan activation = FoundgineYamlConfigurationCompiler.createActivationPlan(compilation, selectedVersions);
        JsonNode root = compilation.document();
        Map<String, JsonNode> models = new HashMap<>();
        for (JsonNode model : root.path("models"))
            models.put(text(model, "name") + "\u0000" + text(model, "version"), model);

        List<FoundgineYamlIntegrationPlan.DatabaseSource> database = new ArrayList<>();
        List<FoundgineYamlIntegrationPlan.ApiSource> apiSources = new ArrayList<>();
        Map<String, JsonNode> selectedDomains = new TreeMap<>();
        for (var model : activation.models()) {
            if (model.database() != null) {
                var db = model.database();
                database.add(new FoundgineYamlIntegrationPlan.DatabaseSource(model.name(), model.version(),
                        db.connectionRef(), db.schema(), db.table(), db.key(), db.propertyMappings()));
            }
            if (model.api() != null) {
                JsonNode domain = findHttpDomain(root, model.api().domainRef());
                if (domain == null) throw invalid("API model '" + model.name() + "' references missing HTTP domain '" + model.api().domainRef() + "'.");
                String baseUrlRef = optionalText(domain, "baseUrlRef");
                if (baseUrlRef == null) throw invalid("HTTP domain '" + model.api().domainRef() + "' must declare baseUrlRef; the host resolves its value.");
                selectedDomains.put(model.api().domainRef(), domain);
                apiSources.add(new FoundgineYamlIntegrationPlan.ApiSource(model.name(), model.version(),
                        model.api().domainRef(), model.api().endpointRefs(), model.api().authenticationRef()));
            }
        }

        List<FoundgineYamlIntegrationPlan.ApiDomain> apiDomains = new ArrayList<>();
        Map<String, String> endpointOwners = new HashMap<>();
        for (var entry : selectedDomains.entrySet()) {
            JsonNode domain = entry.getValue();
            String domainId = text(domain, "id");
            List<FoundgineYamlIntegrationPlan.HttpEndpoint> endpoints = new ArrayList<>();
            for (JsonNode endpoint : domain.path("endpoints")) {
                String endpointId = text(endpoint, "id");
                endpointOwners.put(endpointId, domainId);
                endpoints.add(new FoundgineYamlIntegrationPlan.HttpEndpoint(endpointId,
                        text(endpoint, "method"), text(endpoint, "path"), stringMap(endpoint.path("query")),
                        stringMap(endpoint.path("headers")), optionalText(endpoint, "requestContract"),
                        optionalText(endpoint, "responseContract"), optionalText(endpoint, "timeout"),
                        optionalText(endpoint, "idempotencyKey"), retry(endpoint.path("retry"))));
            }
            apiDomains.add(new FoundgineYamlIntegrationPlan.ApiDomain(domainId, text(domain, "baseUrlRef"),
                    optionalText(domain, "authenticationRef"), endpoints));
        }

        List<FoundgineYamlIntegrationPlan.OperationBinding> operations = new ArrayList<>();
        for (var modelBinding : activation.models()) {
            JsonNode model = models.get(modelBinding.name() + "\u0000" + modelBinding.version());
            String modelDomain = modelBinding.api() == null ? null : modelBinding.api().domainRef();
            // The model declares the operation contract; the data-source integration owns how it executes.
            JsonNode source = FoundgineYamlConfigurationCompiler.dataSourceIntegration(root, modelBinding.name(), modelBinding.version());
            JsonNode policies = source == null ? com.fasterxml.jackson.databind.node.MissingNode.getInstance() : source.path("operations");
            for (JsonNode operation : model.path("operations")) {
                JsonNode policy = policies.path(text(operation, "id"));
                String endpointRef = optionalText(policy, "endpointRef");
                if (endpointRef != null && (!endpointOwners.containsKey(endpointRef)
                        || !Objects.equals(endpointOwners.get(endpointRef), modelDomain)
                        || modelBinding.api() == null || !modelBinding.api().endpointRefs().contains(endpointRef)))
                    throw invalid("Operation '" + text(operation, "id") + "' on '" + modelBinding.name()
                            + "' references endpoint '" + endpointRef + "' outside its selected API source binding.");
                operations.add(new FoundgineYamlIntegrationPlan.OperationBinding(modelBinding.name(), modelBinding.version(),
                        text(operation, "id"), text(operation, "type"), endpointRef,
                        strings(policy.path("hookRefs")), optionalText(operation, "inputContract"),
                        optionalText(operation, "outputContract"), strings(operation.path("requiredClaims")),
                        optionalText(policy, "timeout"), optionalText(policy, "idempotencyKey"), retry(policy.path("retry"))));
            }
        }
        List<FoundgineYamlIntegrationPlan.Mapping> mappings = compileMappings(root);
        return new FoundgineYamlIntegrationPlan(activation.domainName(), activation.domainVersion(),
                compilation.fingerprint(), database, apiSources, apiDomains, operations, mappings);
    }

    /** Compiles the normalized integration plan into the existing Core IntegrationMetadata contract. */
    public static com.foundgine.core.semantic.metadata.IntegrationMetadata compileMetadata(
            FoundgineYamlCompilation compilation, Map<String, String> selectedVersions) {
        Objects.requireNonNull(compilation, "compilation");
        var plan = compile(compilation, selectedVersions);
        var database = plan.databaseSources().stream().map(x -> new com.foundgine.core.semantic.metadata.IntegrationMetadata.DatabaseSourceMetadata(
                x.modelName(), x.modelVersion(), x.connectionRef(), x.schema(), x.table(), x.key(), x.propertyMappings())).toList();
        var apiSources = plan.apiSources().stream().map(x -> new com.foundgine.core.semantic.metadata.IntegrationMetadata.ApiSourceMetadata(
                x.modelName(), x.modelVersion(), x.domainRef(), x.endpointRefs(), x.authenticationRef())).toList();
        var domains = plan.apiDomains().stream().map(domain -> new com.foundgine.core.semantic.metadata.IntegrationMetadata.ApiDomainMetadata(
                domain.id(), domain.baseUrlRef(), domain.authenticationRef(), domain.endpoints().stream().map(endpoint ->
                new com.foundgine.core.semantic.metadata.IntegrationMetadata.ApiEndpointMetadata(endpoint.id(), endpoint.method(),
                        endpoint.path(), endpoint.query(), endpoint.headers(), endpoint.requestContract(), endpoint.responseContract(),
                        endpoint.timeout(), endpoint.idempotencyKey(), toCoreRetry(endpoint.retry()))).toList())).toList();
        var operations = plan.operations().stream().map(operation -> new com.foundgine.core.semantic.metadata.IntegrationMetadata.IntegrationOperationMetadata(
                operation.modelName(), operation.modelVersion(), operation.id(), operation.type(), operation.endpointRef(),
                operation.hookRefs(), operation.inputContract(), operation.outputContract(), operation.requiredClaims(),
                operation.timeout(), operation.idempotencyKey(), toCoreRetry(operation.retry()))).toList();
        var mappings = plan.mappings().stream().map(x -> new com.foundgine.core.semantic.metadata.IntegrationMetadata.MappingMetadata(
                x.id(), x.kind(), x.source(), x.target(), x.transformRef(), x.required())).toList();
        var metadata = new com.foundgine.core.semantic.metadata.IntegrationMetadata(plan.domainName(), plan.domainVersion(),
                plan.configurationFingerprint(), database, apiSources, domains, operations, mappings,
                buildModelMetadata(compilation, selectedVersions), buildAuthenticationMetadata(compilation.document()));
        FoundgineYamlIntegrationValidator.validate(metadata.models());
        return metadata;
    }

    /** Registers compiled integration metadata in the existing Core MetadataRegistry. */
    public static com.foundgine.core.semantic.metadata.IntegrationMetadata registerMetadata(
            FoundgineYamlCompilation compilation,
            com.foundgine.core.semantic.metadata.MetadataRegistry registry,
            Map<String, String> selectedVersions) {
        Objects.requireNonNull(registry, "registry");
        var metadata = compileMetadata(compilation, selectedVersions);
        registry.register(metadata);
        return metadata;
    }

    private static List<com.foundgine.core.semantic.metadata.IntegrationMetadata.ModelContractMetadata> buildModelMetadata(
            FoundgineYamlCompilation compilation, Map<String, String> selectedVersions) {
        FoundgineYamlActivationPlan activation = FoundgineYamlConfigurationCompiler.createActivationPlan(compilation, selectedVersions);
        Map<String, JsonNode> nodes = new HashMap<>();
        for (JsonNode model : compilation.document().path("models"))
            nodes.put(text(model, "name") + "\u0000" + text(model, "version"), model);
        var result = new ArrayList<com.foundgine.core.semantic.metadata.IntegrationMetadata.ModelContractMetadata>();
        for (var binding : activation.models()) {
            JsonNode node = nodes.get(binding.name() + "\u0000" + binding.version());
            var properties = new ArrayList<com.foundgine.core.semantic.metadata.IntegrationMetadata.PropertyMetadata>();
            for (JsonNode property : node.path("properties"))
                properties.add(new com.foundgine.core.semantic.metadata.IntegrationMetadata.PropertyMetadata(
                        text(property, "name"), text(property, "type"), property.path("nullable").asBoolean(false)));
            var relationships = new ArrayList<com.foundgine.core.semantic.metadata.IntegrationMetadata.RelationshipMetadata>();
            for (JsonNode relationship : node.path("semantic").path("relationships"))
                relationships.add(new com.foundgine.core.semantic.metadata.IntegrationMetadata.RelationshipMetadata(
                        text(relationship, "name"), text(relationship, "target"),
                        "many".equals(optionalText(relationship, "cardinality")),
                        optionalText(relationship, "sourceProperty"), optionalText(relationship, "targetProperty")));
            // The read requirement is declared under models[].security.operations.read, when present.
            JsonNode read = node.path("security").path("operations").path("read");
            String policy = optionalText(read, "policyRef");
            result.add(new com.foundgine.core.semantic.metadata.IntegrationMetadata.ModelContractMetadata(
                    binding.name(), binding.version(), properties, relationships, strings(read.path("requiredClaims")),
                    read.path("tenantRequired").asBoolean(false), policy == null ? List.of() : List.of(policy)));
        }
        return List.copyOf(result);
    }

    private static List<com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata> buildAuthenticationMetadata(JsonNode root) {
        var result = new ArrayList<com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata>();
        for (JsonNode auth : root.path("authentication"))
            result.add(new com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata(
                    text(auth, "id"), text(auth, "type"), text(auth, "credentialRef")));
        return List.copyOf(result);
    }

    private static List<FoundgineYamlIntegrationPlan.Mapping> compileMappings(JsonNode root) {
        Set<String> services = new HashSet<>();
        for (JsonNode service : root.path("services")) {
            String id = optionalText(service, "id"); if (id != null) services.add(id);
        }
        Set<String> ids = new HashSet<>(), writes = new HashSet<>(), joins = new HashSet<>();
        List<FoundgineYamlIntegrationPlan.Mapping> result = new ArrayList<>();
        for (JsonNode mapping : root.path("mappings")) {
            String id = text(mapping, "id"), kind = text(mapping, "kind");
            String source = text(mapping, "source"), target = text(mapping, "target");
            String transform = optionalText(mapping, "transformRef");
            if (!ids.add(id)) throw invalid("Duplicate mapping id '" + id + "'.");
            if (!Set.of("property", "request", "response", "cross-entity", "transformation").contains(kind))
                throw invalid("Mapping '" + id + "' has unsupported kind '" + kind + "'.");
            // property, response and transformation all write the target value; request mappings write a source parameter;
            // cross-entity declares a join and is unique among joins.
            boolean writesTarget = kind.equals("property") || kind.equals("response") || kind.equals("transformation");
            if ((writesTarget && !writes.add(target)) || (kind.equals("cross-entity") && !joins.add(target)))
                throw invalid("Mapping target '" + target + "' is declared more than once; mapping is ambiguous.");
            if ((kind.equals("transformation") || transform != null) && (transform == null || !services.contains(transform)))
                throw invalid("Mapping '" + id + "' requires a registered host transformation service '" + (transform == null ? "(missing)" : transform) + "'.");
            result.add(new FoundgineYamlIntegrationPlan.Mapping(id, kind, source, target, transform, mapping.path("required").asBoolean(false)));
        }
        return List.copyOf(result);
    }

    private static com.foundgine.core.semantic.metadata.IntegrationMetadata.RetryPolicyMetadata toCoreRetry(
            FoundgineYamlIntegrationPlan.RetryPolicy retry) {
        return retry == null ? null : new com.foundgine.core.semantic.metadata.IntegrationMetadata.RetryPolicyMetadata(
                retry.maxAttempts(), retry.initialDelay(), retry.maxDelay(), retry.retryOn());
    }

    private static JsonNode findHttpDomain(JsonNode root, String id) {
        for (JsonNode domain : root.path("extensions").path("foundgine.http").path("domains"))
            if (id.equals(optionalText(domain, "id"))) return domain;
        return null;
    }
    private static FoundgineYamlIntegrationPlan.RetryPolicy retry(JsonNode node) {
        if (node == null || !node.isObject()) return null;
        Integer attempts = node.has("maxAttempts") && node.path("maxAttempts").canConvertToInt() ? node.path("maxAttempts").intValue() : null;
        return new FoundgineYamlIntegrationPlan.RetryPolicy(attempts, optionalText(node, "initialDelay"),
                optionalText(node, "maxDelay"), strings(node.path("retryOn")));
    }
    private static Map<String, String> stringMap(JsonNode node) {
        Map<String, String> result = new TreeMap<>();
        if (node != null && node.isObject()) node.fields().forEachRemaining(e -> result.put(e.getKey(), e.getValue().asText()));
        return Map.copyOf(result);
    }
    private static List<String> strings(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node != null && node.isArray()) node.forEach(value -> { if (value.isTextual()) result.add(value.asText()); });
        return List.copyOf(result);
    }
    private static String text(JsonNode node, String field) {
        String value = optionalText(node, field);
        if (value == null) throw invalid("A required integration descriptor value '" + field + "' is missing.");
        return value;
    }
    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || !value.isValueNode() || value.asText().isBlank() ? null : value.asText();
    }
    private static FoundgineYamlConfigurationException invalid(String message) {
        return new FoundgineYamlConfigurationException(List.of(message));
    }
}
