package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata.ModelContractMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.PropertyMetadata;
import java.util.*;

/**
 * Cross-declaration checks over the complete selected integration. Every error is reported together.
 * Existence of relationship targets and join properties is already validated by the configuration compiler;
 * this stage adds the checks that only matter once relationships are stitched across sources.
 */
final class FoundgineYamlIntegrationValidator {
    // Types with a well-defined equality that can be used to join rows from different sources.
    private static final Set<String> JOIN_TYPES = Set.of("string", "int32", "int64", "uuid");

    private FoundgineYamlIntegrationValidator() {}

    static void validate(List<ModelContractMetadata> models) {
        List<String> errors = new ArrayList<>();
        Map<String, ModelContractMetadata> byName = new HashMap<>();
        for (ModelContractMetadata model : models) byName.putIfAbsent(model.name(), model);
        for (ModelContractMetadata model : models) {
            Map<String, String> properties = types(model);
            for (var relationship : model.relationships()) {
                if (relationship.sourceProperty() == null || relationship.targetProperty() == null) continue;
                ModelContractMetadata target = byName.get(relationship.target());
                if (target == null) continue;
                String sourceType = properties.get(relationship.sourceProperty());
                String targetType = types(target).get(relationship.targetProperty());
                if (sourceType == null || targetType == null) continue;
                String label = "Relationship '" + relationship.name() + "' on '" + model.name() + "'";
                if (!JOIN_TYPES.contains(sourceType) || !JOIN_TYPES.contains(targetType))
                    errors.add(label + " joins '" + sourceType + "' to '" + targetType
                            + "'; join keys must be string, int32, int64 or uuid.");
                else if (!sourceType.equals(targetType))
                    errors.add(label + " joins incompatible key types '" + sourceType + "' and '" + targetType
                            + "'; declare a conversion or align the types.");
            }
        }
        if (!errors.isEmpty()) throw new FoundgineYamlConfigurationException(errors);
    }

    private static Map<String, String> types(ModelContractMetadata model) {
        Map<String, String> result = new HashMap<>();
        for (PropertyMetadata property : model.properties()) result.put(property.name(), property.type());
        return result;
    }
}
