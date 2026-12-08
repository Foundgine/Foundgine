package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.MappingMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.ModelContractMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.PropertyMetadata;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Applies the declared mappings between source rows/requests and semantic values. Response projection converts every
 * declared property to its semantic type; request building maps semantic input to source request parameters.
 * Transformation services are resolved from the host at construction, so an unresolved reference fails before execution.
 */
public final class FoundgineYamlMappingProjector {
    private static final Set<String> RESPONSE_KINDS = Set.of("property", "response", "transformation");
    private final IntegrationMetadata integration;
    private final Map<String, IFoundgineYamlTransformation> transformations = new HashMap<>();

    public FoundgineYamlMappingProjector(IntegrationMetadata integration,
            Function<String, IFoundgineYamlTransformation> resolveTransformation) {
        this.integration = Objects.requireNonNull(integration, "integration");
        Objects.requireNonNull(resolveTransformation, "resolveTransformation");
        for (MappingMetadata mapping : integration.mappings()) {
            String ref = mapping.transformRef();
            if (ref == null || transformations.containsKey(ref)) continue;
            IFoundgineYamlTransformation transformation = resolveTransformation.apply(ref);
            if (transformation == null)
                throw new IllegalStateException("Host transformation '" + ref + "' is not registered.");
            transformations.put(ref, transformation);
        }
    }

    /** Projects one source row onto the declared semantic properties of a model. */
    public Map<String, Object> projectResponse(String modelName, String modelVersion, Map<String, Object> sourceRow) {
        Objects.requireNonNull(sourceRow, "sourceRow");
        ModelContractMetadata model = integration.models().stream()
                .filter(x -> x.name().equals(modelName) && x.version().equals(modelVersion)).findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Model '" + modelName + "' version '" + modelVersion + "' is not part of this integration."));
        Map<String, Object> result = new LinkedHashMap<>();
        for (PropertyMetadata property : model.properties()) {
            String path = modelName + "." + property.name();
            MappingMetadata mapping = integration.mappings().stream()
                    .filter(x -> RESPONSE_KINDS.contains(x.kind()) && targetPath(x.target()).equals(path))
                    .findFirst().orElse(null);
            String field = mapping == null ? property.name() : last(mapping.source());
            Object value = sourceRow.get(field);
            if (mapping != null) {
                if (value == null && mapping.required())
                    throw new FoundgineYamlConversionException(path, property.type(), "a required source value is missing");
                if (mapping.transformRef() != null)
                    value = transformations.get(mapping.transformRef()).transform(value, mapping.id());
            }
            result.put(property.name(), FoundgineYamlValueConverter.convert(value, property.type(), property.nullable(), path));
        }
        return result;
    }

    /** Maps semantic input values to source request parameters using the declared request mappings. */
    public Map<String, Object> buildRequest(Map<String, Object> semanticInput) {
        Objects.requireNonNull(semanticInput, "semanticInput");
        Map<String, Object> parameters = new LinkedHashMap<>();
        for (MappingMetadata mapping : integration.mappings()) {
            if (!mapping.kind().equals("request")) continue;
            Object value = semanticInput.get(last(mapping.source()));
            if (value == null && mapping.required())
                throw new IllegalStateException("Request mapping '" + mapping.id() + "' requires a value for '" + mapping.source() + "'.");
            if (mapping.transformRef() != null)
                value = transformations.get(mapping.transformRef()).transform(value, mapping.id());
            parameters.put(last(mapping.target()), value);
        }
        return parameters;
    }

    private static String last(String path) { return path.substring(path.lastIndexOf('.') + 1); }

    /** Normalizes a mapping target to Model.Property, ignoring any leading source qualifier. */
    private static String targetPath(String target) {
        String[] parts = target.split("\\.");
        return parts.length < 2 ? target : parts[parts.length - 2] + "." + parts[parts.length - 1];
    }
}
