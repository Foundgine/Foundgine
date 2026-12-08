package com.foundgine.core.semantic.configuration;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.RelationshipCardinality;
import com.foundgine.core.semantic.SemanticConstraint;
import com.foundgine.core.semantic.SemanticEntityBuilder;
import com.foundgine.core.semantic.SemanticFieldCapabilities;
import java.util.Objects;

/**
 * Typed body of a hand-authored semantic overlay for one entity, declared inline in the fluent model with
 * {@link FoundgineModelRegistrar#semanticOverlay(Class, java.util.function.Consumer)} or
 * {@link FoundgineModelRegistrar#identityMap(Class, java.util.function.Consumer)}. It is the Java implementation for the corresponding Foundgine's
 * {@code SemanticEntityBuilder<TModel>}: property selectors are method references on {@code TModel}, and field ids are
 * derived from the entity name and the model's field naming, exactly as the structural metadata derives them, so the
 * overlay merges onto the discovered fields.
 */
public final class FoundgineSemanticEntityBuilder<TModel> {
    private final SemanticEntityBuilder inner;
    private final String entityName;
    private final FieldNaming naming;

    FoundgineSemanticEntityBuilder(SemanticEntityBuilder inner, String entityName, FieldNaming naming) {
        this.inner = inner;
        this.entityName = entityName;
        this.naming = naming;
    }

    /** Declares a historical or synonymous name for the entity. */
    public FoundgineSemanticEntityBuilder<TModel> alias(String alias) {
        inner.alias(alias);
        return this;
    }

    /** Declares an entity alias with an evidence weight (1-100). */
    public FoundgineSemanticEntityBuilder<TModel> alias(String alias, Integer weight) {
        inner.alias(alias, weight);
        return this;
    }

    public FoundgineSemanticEntityBuilder<TModel> aliases(String... values) {
        inner.aliases(values);
        return this;
    }

    /** Names the identity member. The structural identity of the discovered entity is kept when overlaid. */
    public FoundgineSemanticEntityBuilder<TModel> identity(PropertyRef<TModel, ?> property) {
        String name = semanticName(property);
        inner.identity(FieldId.create(entityName, name), name);
        return this;
    }

    /** Declares a field with the default capabilities. */
    public FoundgineSemanticEntityBuilder<TModel> field(PropertyRef<TModel, ?> property) {
        return field(property, SemanticFieldCapabilities.DEFAULT);
    }

    /** Declares a field with explicit {@link SemanticFieldCapabilities} flags, for example {@code DEFAULT | WRITABLE}. */
    public FoundgineSemanticEntityBuilder<TModel> field(PropertyRef<TModel, ?> property, byte capabilities) {
        MemberRef member = PropertyReflection.resolve(property);
        inner.field(
                FieldId.create(entityName, naming.apply(member.name())),
                naming.apply(member.name()),
                member.type(),
                null,
                capabilities);
        return this;
    }

    public FoundgineSemanticEntityBuilder<TModel> fieldAlias(PropertyRef<TModel, ?> property, String alias) {
        inner.fieldAlias(FieldId.create(entityName, semanticName(property)), alias);
        return this;
    }

    public FoundgineSemanticEntityBuilder<TModel> fieldAlias(
            PropertyRef<TModel, ?> property, String alias, Integer weight) {
        inner.fieldAlias(FieldId.create(entityName, semanticName(property)), alias, weight);
        return this;
    }

    public FoundgineSemanticEntityBuilder<TModel> fieldAliases(PropertyRef<TModel, ?> property, String... values) {
        inner.fieldAliases(FieldId.create(entityName, semanticName(property)), values);
        return this;
    }

    /** Adds a constraint (pattern, range, ...) to a field already declared with {@link #field(PropertyRef)}. */
    public FoundgineSemanticEntityBuilder<TModel> constraint(
            PropertyRef<TModel, ?> property, SemanticConstraint constraint) {
        inner.constraint(FieldId.create(entityName, semanticName(property)), Objects.requireNonNull(constraint));
        return this;
    }

    /**
     * Declares a relationship to another overlaid entity. Use {@code EntityId.create("Name")} for the target; it must
     * be declared by another overlay in the same model.
     */
    public FoundgineSemanticEntityBuilder<TModel> relationship(
            String name, EntityId target, RelationshipCardinality cardinality) {
        inner.relationship(name, target, cardinality);
        return this;
    }

    /**
     * Declares a relationship with a key selector on each side, the Java form of C#'s
     * {@code Relationship<TTarget>(name, from, to, target, cardinality)}. {@code from} is the key on this model and
     * {@code to} the matching key on the target model; both must have the same type (primitives compare as their
     * boxed type), which is checked here. The selectors validate the declaration; the relationship itself is the same
     * as the three-argument form, and the target must be declared by another overlay in the same model.
     */
    public <TTarget> FoundgineSemanticEntityBuilder<TModel> relationship(
            String name,
            PropertyRef<TModel, ?> from,
            PropertyRef<TTarget, ?> to,
            EntityId target,
            RelationshipCardinality cardinality) {
        MemberRef fromMember = PropertyReflection.resolve(from);
        MemberRef toMember = PropertyReflection.resolve(to);
        Class<?> fromType = PropertyReflection.box(fromMember.type());
        Class<?> toType = PropertyReflection.box(toMember.type());
        if (!fromType.equals(toType))
            throw new IllegalArgumentException(
                    "Relationship '"
                            + entityName
                            + "."
                            + name
                            + "' maps key '"
                            + fromMember.name()
                            + "' ("
                            + fromType.getSimpleName()
                            + ") to key '"
                            + toMember.name()
                            + "' ("
                            + toType.getSimpleName()
                            + "); both keys must have the same type.");
        return relationship(name, target, cardinality);
    }

    private String semanticName(PropertyRef<TModel, ?> property) {
        return naming.apply(PropertyReflection.resolve(property).name());
    }
}
