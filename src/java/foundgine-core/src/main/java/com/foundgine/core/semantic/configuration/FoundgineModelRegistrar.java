package com.foundgine.core.semantic.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Registers configurations on a {@link FoundgineModel}. This is the central-registration
 * counterpart of C#'s non-generic {@code FoundgineModelBuilder}; Java cannot declare a generic
 * and a non-generic class with the same name, and {@link FoundgineModelBuilder} is the
 * per-entity builder.
 */
public final class FoundgineModelRegistrar {
    private final FoundgineConfigurationContext context;

    FoundgineModelRegistrar(FoundgineConfigurationContext context) {
        this.context = context;
    }

    /** The configuration state this registrar writes to; used by layers above Core such as Runtime authorization. */
    public FoundgineConfigurationContext context() {
        return context;
    }

    /** Applies a configuration class that has a no-argument constructor. */
    public FoundgineModelRegistrar configure(Class<? extends IFoundgineConfiguration> configuration) {
        Objects.requireNonNull(configuration, "configuration");
        try {
            var constructor = configuration.getDeclaredConstructor();
            constructor.setAccessible(true);
            return configure(constructor.newInstance());
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    configuration.getName()
                            + " needs a no-argument constructor, or pass an instance to configure(...).",
                    e);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot create " + configuration.getName() + ".", e);
        }
    }

    /** Applies an already constructed configuration (for example one that needs constructor arguments). */
    public FoundgineModelRegistrar configure(IFoundgineConfiguration configuration) {
        Objects.requireNonNull(configuration, "configuration");
        configuration.apply(context);
        return this;
    }

    /**
     * Configures the semantic side of one model inline, without a configuration class. Same as a
     * {@link FoundgineModelConfiguration} with this body. A model that needs nothing beyond its type name needs no
     * registration at all once it has an entity map.
     */
    public <TModel> FoundgineModelRegistrar semantic(
            Class<TModel> modelType, Consumer<FoundgineModelBuilder<TModel>> configure) {
        Objects.requireNonNull(modelType, "modelType");
        Objects.requireNonNull(configure, "configure");
        configure.accept(new FoundgineModelBuilder<>(context.addModel(modelType)));
        return this;
    }

    /**
     * Configures the persistence side of one storage type inline, without a configuration class. Same as a
     * {@link FoundginePersistenceConfiguration} with this body.
     */
    public <TEntity> FoundgineModelRegistrar persistence(
            Class<TEntity> entityType, Consumer<FoundginePersistenceBuilder<TEntity>> configure) {
        Objects.requireNonNull(entityType, "entityType");
        Objects.requireNonNull(configure, "configure");
        configure.accept(new FoundginePersistenceBuilder<>(context.addPersistence(entityType)));
        return this;
    }

    /**
     * Maps a type that is both the semantic model and the storage type onto itself by convention (same as
     * {@code configure(new FoundgineIdentityEntityMap<>(type))}).
     */
    public <T> FoundgineModelRegistrar identityMap(Class<T> type) {
        Objects.requireNonNull(type, "type");
        return configure(new FoundgineIdentityEntityMap<>(type));
    }

    /** {@link #identityMap(Class)} plus a hand-authored semantic overlay for the same type, in one registration. */
    public <T> FoundgineModelRegistrar identityMap(
            Class<T> type, Consumer<FoundgineSemanticEntityBuilder<T>> semantic) {
        return identityMap(type, semantic, null);
    }

    /** As {@link #identityMap(Class, Consumer)} with an explicit semantic entity name. */
    public <T> FoundgineModelRegistrar identityMap(
            Class<T> type, Consumer<FoundgineSemanticEntityBuilder<T>> semantic, String entityName) {
        return identityMap(type).semanticOverlay(type, semantic, entityName);
    }

    /**
     * Declares the hand-authored semantic overlay of one entity inline. The structure (entities, fields, identities and
     * direct relationships) still comes from the model and persistence configuration; the overlay adds application
     * meaning on top and is applied by {@code SemanticModelDiscovery.fromMetadata}, matching entities by semantic name.
     * The entity name defaults to the name given with {@code toEntity(...)}, else the type's simple name.
     */
    public <T> FoundgineModelRegistrar semanticOverlay(
            Class<T> modelType, Consumer<FoundgineSemanticEntityBuilder<T>> configure) {
        return semanticOverlay(modelType, configure, null);
    }

    /** As {@link #semanticOverlay(Class, Consumer)} with an explicit semantic entity name, which wins. */
    public <T> FoundgineModelRegistrar semanticOverlay(
            Class<T> modelType, Consumer<FoundgineSemanticEntityBuilder<T>> configure, String entityName) {
        Objects.requireNonNull(modelType, "modelType");
        Objects.requireNonNull(configure, "configure");
        if (entityName != null && entityName.isBlank())
            throw new IllegalArgumentException("Entity name cannot be blank.");

        context.semanticOverlays.add(
                (overlay, ctx) -> {
                    var model = ctx.models.get(modelType);
                    String name =
                            entityName != null
                                    ? entityName
                                    : model != null && model.entityName != null
                                            ? model.entityName
                                            : modelType.getSimpleName();
                    FieldNaming naming = model != null ? model.fieldNaming : FieldNaming.AS_DECLARED;
                    try {
                        overlay.entity(
                                com.foundgine.core.abstractions.EntityId.create(name),
                                name,
                                entity ->
                                        configure.accept(
                                                new FoundgineSemanticEntityBuilder<>(entity, name, naming)));
                    } catch (IllegalStateException ex) {
                        if (ex.getMessage() != null && ex.getMessage().contains("already registered"))
                            throw new IllegalStateException(
                                    "Semantic overlay for entity '" + name + "' is declared more than once.", ex);
                        throw ex;
                    }
                });
        return this;
    }

    /**
     * Declares several hand-authored semantic entities in one body, for overlays that are easier to read together or
     * that need ids and traversals directly. Equivalent to repeating {@link #semanticOverlay(Class, Consumer)}.
     */
    public FoundgineModelRegistrar semanticOverlay(
            Consumer<com.foundgine.core.semantic.SemanticModelBuilder> configure) {
        Objects.requireNonNull(configure, "configure");
        context.semanticOverlays.add((overlay, ctx) -> configure.accept(overlay));
        return this;
    }

    /** Registers provider-neutral integration metadata (for example compiled from YAML) with the model registry. */
    public FoundgineModelRegistrar integrationMetadata(IntegrationMetadata metadata) {
        context.integrationMetadata.add(Objects.requireNonNull(metadata, "metadata"));
        return this;
    }

    /** Applies {@link #identityMap(Class)} to each listed type, replacing one registration line per entity. */
    public FoundgineModelRegistrar identityMaps(Class<?>... types) {
        Objects.requireNonNull(types, "types");
        for (Class<?> type : types) identityMap(Objects.requireNonNull(type, "type"));
        return this;
    }

    /**
     * Configures the foreign keys that realise semantic relationships inline, without a
     * {@link FoundgineConnectionConfiguration} class. Same as a connection configuration with this body.
     */
    public FoundgineModelRegistrar connection(Consumer<FoundgineConnectionBuilder> configure) {
        Objects.requireNonNull(configure, "configure");
        configure.accept(new FoundgineConnectionBuilder(context));
        return this;
    }
}
