package com.foundgine.core.semantic.configuration;

import com.foundgine.core.semantic.configuration.ConfigurationDefinitions.*;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Collects configuration state. Opaque to applications; created by {@link FoundgineModel}. */
public final class FoundgineConfigurationContext {
    final Map<Class<?>, ModelDefinition> models = new LinkedHashMap<>();
    final Map<Class<?>, PersistenceDefinition> persistence = new LinkedHashMap<>();
    final List<EntityMapDefinition> maps = new ArrayList<>();
    final List<ConnectionDefinition> connections = new ArrayList<>();
    final List<ModelConnectionDefinition> modelConnections = new ArrayList<>();
    final List<IntegrationMetadata> integrationMetadata = new ArrayList<>();
    /** Deferred semantic-overlay declarations; evaluated by the compiler once model names and field naming are known. */
    final List<java.util.function.BiConsumer<com.foundgine.core.semantic.SemanticModelBuilder, FoundgineConfigurationContext>>
            semanticOverlays = new ArrayList<>();
    private final Map<Class<?>, Object> features = new LinkedHashMap<>();
    private final List<Runnable> extensionValidators = new ArrayList<>();

    FoundgineConfigurationContext() {}

    /** A relationship declared on a semantic model: its explicit name (or null) and its navigation member name. */
    public record RelationshipDeclaration(String name, String navigation) {}

    /**
     * Extension slot for layers above Core (for example Runtime authorization). Core never interprets the
     * contents.
     */
    public <T> T feature(Class<T> type) {
        return type.cast(features.get(java.util.Objects.requireNonNull(type, "type")));
    }

    public <T> void setFeature(Class<T> type, T value) {
        features.put(java.util.Objects.requireNonNull(type, "type"), java.util.Objects.requireNonNull(value, "value"));
    }

    /** Registers a check that {@link FoundgineModel#build()} runs after the configuration has been collected. */
    public void addValidator(Runnable validator) {
        extensionValidators.add(java.util.Objects.requireNonNull(validator, "validator"));
    }

    void validateExtensions() {
        for (Runnable validator : extensionValidators) validator.run();
    }

    /** Entity name per configured semantic model type, including models that only appear in an entity map. */
    public Map<Class<?>, String> semanticEntityNames() {
        Map<Class<?>, String> names = new LinkedHashMap<>();
        models.forEach((type, model) -> names.put(type, model.entityName != null ? model.entityName : type.getSimpleName()));
        maps.forEach(map -> names.putIfAbsent(map.modelType, map.modelType.getSimpleName()));
        return names;
    }

    /** The relationships declared by fluent model configuration and YAML integration metadata. */
    public List<RelationshipDeclaration> relationships(Class<?> modelType) {
        ModelDefinition model = models.get(modelType);
        String entityName = model == null || model.entityName == null ? modelType.getSimpleName() : model.entityName;
        List<RelationshipDeclaration> result = new ArrayList<>();
        if (model != null)
            for (RelationshipDefinition relationship : model.relationships)
                result.add(new RelationshipDeclaration(relationship.name, relationship.navigation.name()));
        for (IntegrationMetadata metadata : integrationMetadata)
            for (var integrationModel : metadata.models())
                if (integrationModel.name().equals(entityName))
                    for (var relationship : integrationModel.relationships())
                        if (result.stream().noneMatch(existing -> existing.name() != null && existing.name().equals(relationship.name())))
                            result.add(new RelationshipDeclaration(relationship.name(), relationship.name()));
        return result.isEmpty() ? null : List.copyOf(result);
    }

    ModelDefinition addModel(Class<?> modelType) {
        if (models.containsKey(modelType))
            throw new IllegalStateException(
                    "Semantic model '" + modelType.getSimpleName() + "' is configured more than once.");
        ModelDefinition definition = new ModelDefinition(modelType);
        models.put(modelType, definition);
        return definition;
    }

    PersistenceDefinition addPersistence(Class<?> entityType) {
        if (persistence.containsKey(entityType))
            throw new IllegalStateException(
                    "Persistence model '" + entityType.getSimpleName() + "' is configured more than once.");
        PersistenceDefinition definition = new PersistenceDefinition(entityType);
        persistence.put(entityType, definition);
        return definition;
    }

    EntityMapDefinition addMap(Class<?> modelType, Class<?> entityType) {
        for (EntityMapDefinition existing : maps) {
            if (existing.modelType == modelType)
                throw new IllegalStateException(
                        "Model '" + modelType.getSimpleName() + "' already has an entity map.");
            if (existing.entityType == entityType)
                throw new IllegalStateException(
                        "Persistence model '"
                                + entityType.getSimpleName()
                                + "' is already mapped from another semantic model.");
        }
        EntityMapDefinition definition = new EntityMapDefinition(modelType, entityType);
        maps.add(definition);
        return definition;
    }

    ModelConnectionDefinition addModelConnection(Class<?> modelType, Class<?> entityType, String member) {
        ModelConnectionDefinition definition = new ModelConnectionDefinition(modelType, entityType, member);
        modelConnections.add(definition);
        return definition;
    }

    ConnectionDefinition addConnection(Class<?> sourceModel, Class<?> targetModel, String navigation) {
        ConnectionDefinition definition = new ConnectionDefinition(sourceModel, targetModel, navigation);
        connections.add(definition);
        return definition;
    }
}
