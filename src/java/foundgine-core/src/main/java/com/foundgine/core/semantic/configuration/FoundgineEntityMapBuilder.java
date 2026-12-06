package com.foundgine.core.semantic.configuration;

import com.foundgine.core.semantic.configuration.ConfigurationDefinitions.EntityMapDefinition;
import com.foundgine.core.semantic.configuration.ConfigurationDefinitions.MemberPair;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class FoundgineEntityMapBuilder<TModel, TEntity> {
    private final EntityMapDefinition definition;

    FoundgineEntityMapBuilder(EntityMapDefinition definition) {
        this.definition = definition;
    }

    /** Selects a model member to map. Complete the mapping with {@code .to(Storage::getMember)}. */
    public <TProperty> FoundgineEntityMapPropertyBuilder<TModel, TEntity, TProperty> property(
            PropertyRef<TModel, TProperty> modelProperty) {
        return new FoundgineEntityMapPropertyBuilder<>(definition, PropertyReflection.resolve(modelProperty));
    }

    /**
     * Maps every model member that is not mapped yet to the storage member with the same name and the same type.
     * Only value-like members are considered (primitives and their boxes, {@code String}, enums, {@code BigDecimal},
     * {@code BigInteger}, {@code UUID}, {@code java.time} types and {@code java.util.Date}); navigation members and
     * collections are never mapped.
     *
     * <p>Call it after any explicit {@code property(...).to(...)} lines (renames, differing names) so the explicit
     * lines win. The convention is strict: a model member with no storage member of the same name, or with a
     * different type, makes this method throw, listing every problem. List deliberate gaps in {@code ignore}.
     *
     * <p>Unlike the explicit method references, this reads the properties of both types by reflection. Keep the
     * explicit form where the model must be built without reflection.
     */
    @SafeVarargs
    public final FoundgineEntityMapBuilder<TModel, TEntity> convention(PropertyRef<TModel, ?>... ignore) {
        java.util.Objects.requireNonNull(ignore, "ignore");

        Set<String> ignored = new HashSet<>();
        for (PropertyRef<TModel, ?> selector : ignore) ignored.add(PropertyReflection.resolve(selector).name());

        Map<String, MemberRef> entityProperties = new LinkedHashMap<>();
        for (MemberRef property : PropertyReflection.readableProperties(definition.entityType))
            entityProperties.putIfAbsent(property.name(), property);

        String modelName = definition.modelType.getSimpleName();
        String entityName = definition.entityType.getSimpleName();
        List<String> problems = new ArrayList<>();
        List<MemberPair> added = new ArrayList<>();
        for (MemberRef property : PropertyReflection.readableProperties(definition.modelType)) {
            if (!isConventionType(property.type())) continue;

            String name = property.name();
            if (ignored.contains(name) || mapped(name)) continue;

            MemberRef entityProperty = entityProperties.get(name);
            if (entityProperty == null)
                problems.add(modelName + "." + name + " has no member named '" + name + "' on " + entityName);
            else if (PropertyReflection.box(entityProperty.type()) != PropertyReflection.box(property.type()))
                problems.add(
                        modelName
                                + "."
                                + name
                                + " ("
                                + property.type().getSimpleName()
                                + ") differs in type from "
                                + entityName
                                + "."
                                + name
                                + " ("
                                + entityProperty.type().getSimpleName()
                                + ")");
            else added.add(new MemberPair(property, entityProperty));
        }

        if (!problems.isEmpty())
            throw new IllegalStateException(
                    "Convention mapping "
                            + modelName
                            + " -> "
                            + entityName
                            + " failed: "
                            + String.join("; ", problems)
                            + ". Map these members explicitly with property(...).to(...) before convention(),"
                            + " or pass them to convention(ignore).");

        definition.properties.addAll(added);
        return this;
    }

    private boolean mapped(String modelMember) {
        for (MemberPair existing : definition.properties)
            if (existing.model().name().equals(modelMember)) return true;
        return false;
    }

    private static boolean isConventionType(Class<?> type) {
        return type.isPrimitive()
                || type == String.class
                || type.isEnum()
                || type == Boolean.class
                || type == Character.class
                || type == Byte.class
                || type == Short.class
                || type == Integer.class
                || type == Long.class
                || type == Float.class
                || type == Double.class
                || type == java.math.BigDecimal.class
                || type == java.math.BigInteger.class
                || type == java.util.UUID.class
                || java.util.Date.class.isAssignableFrom(type)
                || type.getPackageName().equals("java.time");
    }
}
