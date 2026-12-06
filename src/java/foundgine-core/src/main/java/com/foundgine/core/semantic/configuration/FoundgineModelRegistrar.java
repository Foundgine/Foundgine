package com.foundgine.core.semantic.configuration;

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
