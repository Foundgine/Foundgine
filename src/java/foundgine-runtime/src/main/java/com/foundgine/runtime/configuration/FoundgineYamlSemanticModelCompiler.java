package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.runtime.semantics.FoundgineModelCatalog;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

/**
 * Materializes selected YAML v1 model versions as the ordinary Foundgine semantic contract.
 * YAML is a configuration frontend; the result is a frozen SemanticModel and is registered
 * through the existing MetadataRegistry semantic-overlay pipeline.
 */
public final class FoundgineYamlSemanticModelCompiler {
    private FoundgineYamlSemanticModelCompiler() {}

    public static SemanticModel compile(
            FoundgineYamlCompilation compilation, Map<String, String> selectedVersions) {
        Objects.requireNonNull(compilation, "compilation");
        var plan = FoundgineYamlConfigurationCompiler.createActivationPlan(compilation, selectedVersions);
        JsonNode root = compilation.document();
        Map<String, JsonNode> sourceModels = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (JsonNode model : root.path("models"))
            sourceModels.put(text(model, "name") + "\u0000" + text(model, "version"), model);

        var builder = new SemanticModelBuilder();
        for (var binding : plan.models()) {
            JsonNode model = sourceModels.get(binding.name() + "\u0000" + binding.version());
            List<JsonNode> properties = new ArrayList<>();
            model.path("properties").forEach(properties::add);
            String identityName = resolveIdentityProperty(properties, binding);
            JsonNode semantic = model.path("semantic");
            EntityId entityId = EntityId.create(binding.name());

            builder.entity(entityId, binding.name(), entity -> {
                entity.identity(FieldId.create(binding.name(), identityName), identityName);
                for (String alias : strings(semantic.path("aliases"))) entity.alias(alias);
                JsonNode weightedAliases = semantic.path("aliasWeights");
                if (weightedAliases.isObject()) {
                    var fields = weightedAliases.fields();
                    while (fields.hasNext()) {
                        var entry = fields.next();
                        entity.alias(entry.getKey(), entry.getValue().asInt());
                    }
                }
                for (JsonNode property : properties) {
                    String name = text(property, "name");
                    if (property.has("semantic") && !property.path("semantic").asBoolean(true)) {
                        if (name.equalsIgnoreCase(identityName))
                            throw new FoundgineYamlConfigurationException(List.of(
                                    "Identity property '" + binding.name() + "." + name + "' cannot be excluded from the semantic model."));
                        continue;
                    }
                    Class<?> clrType = clrType(text(property, "type"));
                    byte capabilities = SemanticFieldCapabilities.DEFAULT;
                    boolean nullable = property.has("nullable") && property.path("nullable").asBoolean(false);
                    entity.field(FieldId.create(binding.name(), name), name, clrType,
                            SemanticType.fromClass(clrType), capabilities, nullable, optionalText(property, "classification"));
                }
                for (JsonNode relationship : semantic.path("relationships")) {
                    String name = text(relationship, "name");
                    String target = text(relationship, "target");
                    RelationshipCardinality cardinality = "many".equalsIgnoreCase(optionalText(relationship, "cardinality"))
                            ? RelationshipCardinality.MANY : RelationshipCardinality.ONE;
                    entity.relationship(name, EntityId.create(target), cardinality);
                    var relationshipId = com.foundgine.core.abstractions.RelationshipId.create(binding.name(), name);
                    for (String alias : strings(relationship.path("aliases"))) entity.relationshipAlias(relationshipId, alias);
                    JsonNode weightedRelationshipAliases = relationship.path("aliasWeights");
                    if (weightedRelationshipAliases.isObject()) {
                        var aliases = weightedRelationshipAliases.fields();
                        while (aliases.hasNext()) {
                            var entry = aliases.next();
                            entity.relationshipAlias(relationshipId, entry.getKey(), entry.getValue().asInt());
                        }
                    }
                }
            });
        }
        return builder.build().withVersionLabel(plan.domainVersion()).freeze();
    }

    /** Registers the compiled semantic contract as an overlay in the existing metadata registry. */
    public static SemanticModel registerSemanticOverlay(
            FoundgineYamlCompilation compilation,
            MetadataRegistry registry,
            Map<String, String> selectedVersions) {
        Objects.requireNonNull(registry, "registry");
        SemanticModel model = compile(compilation, selectedVersions);
        registry.registerSemanticOverlay(model);
        return model;
    }

    /** Creates the existing model catalog with the YAML domain release as its explicit label. */
    public static FoundgineModelCatalog createModelCatalog(
            FoundgineYamlCompilation compilation, Map<String, String> selectedVersions) {
        SemanticModel model = compile(compilation, selectedVersions);
        String label = model.versionLabel().orElseThrow(() -> new IllegalStateException("Compiled YAML model has no release label."));
        return new FoundgineModelCatalog(Map.of(label, model), label);
    }

    private static String resolveIdentityProperty(List<JsonNode> properties, FoundgineYamlActivationPlan.ModelBinding binding) {
        List<String> explicit = properties.stream()
                .filter(p -> "identifier".equalsIgnoreCase(optionalText(p, "classification")))
                .map(p -> text(p, "name")).toList();
        if (explicit.size() > 1)
            throw new FoundgineYamlConfigurationException(List.of(
                    "Model '" + binding.name() + "' version '" + binding.version() + "' declares multiple identifier properties."));
        if (explicit.size() == 1) return explicit.get(0);
        for (JsonNode property : properties)
            if ("Id".equalsIgnoreCase(text(property, "name"))) return text(property, "name");
        if (binding.database() != null) {
            List<String> keyProperties = binding.database().propertyMappings().entrySet().stream()
                    .filter(e -> binding.database().key().stream().anyMatch(k -> k.equalsIgnoreCase(e.getValue())))
                    .map(Map.Entry::getKey).distinct().toList();
            if (keyProperties.size() == 1 && properties.stream().anyMatch(p -> text(p, "name").equalsIgnoreCase(keyProperties.get(0))))
                return keyProperties.get(0);
        }
        throw new FoundgineYamlConfigurationException(List.of(
                "Model '" + binding.name() + "' version '" + binding.version()
                        + "' must identify one property using classification: identifier, the conventional Id name, or a DB key mapping."));
    }

    private static Class<?> clrType(String type) {
        return switch (type) {
            case "string" -> String.class;
            case "boolean" -> Boolean.class;
            case "int32" -> Integer.class;
            case "int64" -> Long.class;
            case "decimal" -> BigDecimal.class;
            case "float32" -> Float.class;
            case "float64" -> Double.class;
            case "uuid" -> UUID.class;
            case "date" -> LocalDate.class;
            case "time" -> LocalTime.class;
            case "datetime" -> Instant.class;
            case "binary" -> byte[].class;
            case "object" -> Object.class;
            case "array" -> Object[].class;
            default -> throw new FoundgineYamlConfigurationException(List.of("Unsupported semantic property type '" + type + "'."));
        };
    }

    private static List<String> strings(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node != null && node.isArray()) node.forEach(value -> { if (value.isTextual()) result.add(value.asText()); });
        return List.copyOf(result);
    }

    private static String text(JsonNode node, String field) {
        String value = optionalText(node, field);
        if (value == null || value.isBlank())
            throw new FoundgineYamlConfigurationException(List.of("A required YAML string value '" + field + "' is missing."));
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
