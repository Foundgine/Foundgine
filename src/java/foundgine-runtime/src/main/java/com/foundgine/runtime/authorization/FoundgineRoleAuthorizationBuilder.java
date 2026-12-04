package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.MemberRef;
import com.foundgine.core.semantic.configuration.PropertyRef;
import com.foundgine.core.semantic.configuration.PropertyReflection;
import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Role-scoped entity read declarations. */
public final class FoundgineRoleAuthorizationBuilder<TActor> {
    private final List<AuthorizationRule> rules;

    FoundgineRoleAuthorizationBuilder(List<AuthorizationRule> rules) { this.rules = rules; }

    /** Grants unrestricted read access and query-root eligibility. */
    public FoundgineRoleAuthorizationBuilder<TActor> read(Class<?> entityType) {
        return add(entityType, false, null, false);
    }

    /** Grants a conditional row read where an actor claim must equal an entity member. */
    public <TEntity, TValue> FoundgineRoleAuthorizationBuilder<TActor> readWhere(
            Class<TEntity> entityType,
            PropertyRef<TActor, TValue> actorProperty,
            PropertyRef<TEntity, TValue> entityProperty) {
        MemberRef actor = PropertyReflection.resolve(actorProperty);
        MemberRef entity = PropertyReflection.resolve(entityProperty);
        if (PropertyReflection.box(actor.type()) != PropertyReflection.box(entity.type()))
            throw new IllegalArgumentException("Row predicate member types must match: " + actor.name() + " and " + entity.name());
        AuthorizationPredicate predicate = AuthorizationPredicate.equal(
                AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("user"), AuthorizationMemberNames.semantic(actor.name())),
                AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), AuthorizationMemberNames.semantic(entity.name())));
        return add(entityType, false, predicate, false);
    }

    /** Grants access only through an already-authorized parent; not a query root. */
    public FoundgineRoleAuthorizationBuilder<TActor> readNested(Class<?> entityType) {
        return add(entityType, true, null, false);
    }

    /** Explicitly replaces this role's declaration for an entity in an overlay. */
    public FoundgineRoleAuthorizationBuilder<TActor> overrideRead(Class<?> entityType) {
        return add(entityType, false, null, true);
    }

    /** Explicitly replaces this role's declaration with nested-only access in an overlay. */
    public FoundgineRoleAuthorizationBuilder<TActor> overrideReadNested(Class<?> entityType) {
        return add(entityType, true, null, true);
    }

    /** Explicitly replaces this role's row predicate in an overlay. */
    public <TEntity, TValue> FoundgineRoleAuthorizationBuilder<TActor> overrideReadWhere(
            Class<TEntity> entityType,
            PropertyRef<TActor, TValue> actorProperty,
            PropertyRef<TEntity, TValue> entityProperty) {
        MemberRef actor = PropertyReflection.resolve(actorProperty);
        MemberRef entity = PropertyReflection.resolve(entityProperty);
        if (PropertyReflection.box(actor.type()) != PropertyReflection.box(entity.type()))
            throw new IllegalArgumentException("Row predicate member types must match.");
        AuthorizationPredicate predicate = AuthorizationPredicate.equal(
                AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("user"), AuthorizationMemberNames.semantic(actor.name())),
                AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), AuthorizationMemberNames.semantic(entity.name())));
        return add(entityType, false, predicate, true);
    }

    /** Grants create permission without granting query-root access. */
    public FoundgineRoleAuthorizationBuilder<TActor> create(Class<?> entityType) { return addOperation(entityType, AuthorizationDeclarationIr.Operation.CREATE); }
    /** Grants update permission without granting query-root access. */
    public FoundgineRoleAuthorizationBuilder<TActor> update(Class<?> entityType) { return addOperation(entityType, AuthorizationDeclarationIr.Operation.UPDATE); }
    /** Grants delete permission without granting query-root access. */
    public FoundgineRoleAuthorizationBuilder<TActor> delete(Class<?> entityType) { return addOperation(entityType, AuthorizationDeclarationIr.Operation.DELETE); }

    /** Restricts readable fields to a direct entity property. */
    public <TEntity, TValue> FoundgineRoleAuthorizationBuilder<TActor> fieldRead(Class<TEntity> entityType, PropertyRef<TEntity, TValue> property) {
        return addMember(entityType, AuthorizationMemberNames.semantic(PropertyReflection.resolve(property).name()), AuthorizationDeclarationIr.Operation.READ, false);
    }
    /** Restricts writable fields to a direct entity property. */
    public <TEntity, TValue> FoundgineRoleAuthorizationBuilder<TActor> fieldWrite(Class<TEntity> entityType, PropertyRef<TEntity, TValue> property) {
        return addMember(entityType, AuthorizationMemberNames.semantic(PropertyReflection.resolve(property).name()), AuthorizationDeclarationIr.Operation.UPDATE, false);
    }
    /** Restricts readable relationships to a direct entity property. */
    public <TEntity, TValue> FoundgineRoleAuthorizationBuilder<TActor> relationshipRead(Class<TEntity> entityType, PropertyRef<TEntity, TValue> property) {
        return addMember(entityType, AuthorizationMemberNames.semantic(PropertyReflection.resolve(property).name()), AuthorizationDeclarationIr.Operation.READ, true);
    }
    /** Restricts readable relationships declared by semantic name (useful for record models without navigation properties). */
    public FoundgineRoleAuthorizationBuilder<TActor> relationshipRead(Class<?> entityType, String relationshipName) {
        return addRelationshipMember(entityType, relationshipName, AuthorizationDeclarationIr.Operation.READ);
    }
    /** Restricts writable relationships to a direct entity property. */
    public <TEntity, TValue> FoundgineRoleAuthorizationBuilder<TActor> relationshipWrite(Class<TEntity> entityType, PropertyRef<TEntity, TValue> property) {
        return addMember(entityType, AuthorizationMemberNames.semantic(PropertyReflection.resolve(property).name()), AuthorizationDeclarationIr.Operation.UPDATE, true);
    }
    /** Restricts writable relationships declared by semantic name (useful for record models without navigation properties). */
    public FoundgineRoleAuthorizationBuilder<TActor> relationshipWrite(Class<?> entityType, String relationshipName) {
        return addRelationshipMember(entityType, relationshipName, AuthorizationDeclarationIr.Operation.UPDATE);
    }

    private FoundgineRoleAuthorizationBuilder<TActor> addRelationshipMember(
            Class<?> entityType, String relationshipName, AuthorizationDeclarationIr.Operation operation) {
        if (relationshipName == null || relationshipName.isBlank())
            throw new IllegalArgumentException("Relationship name is required.");
        int index = findOrCreate(entityType);
        AuthorizationRule rule = rules.get(index);
        var grants = new LinkedHashMap<String, AuthorizationDeclarationIr.MemberGrant>();
        rule.relationships().forEach(x -> grants.put(x.member(), x));
        var current = grants.containsKey(relationshipName.trim())
                ? grants.get(relationshipName.trim()).operations() : List.<AuthorizationDeclarationIr.Operation>of();
        var operations = new ArrayList<>(current);
        if (!operations.contains(operation)) operations.add(operation);
        grants.put(relationshipName.trim(), new AuthorizationDeclarationIr.MemberGrant(relationshipName.trim(), operations));
        rules.set(index, rule.withRelationships(new ArrayList<>(grants.values())));
        return this;
    }
    /**
     * Restricts which scalar fields this role may read and write on the entity. Every field is included until narrowed:
     * {@code .fields(Customer.class, f -> f.excludeAll().include(Customer::id, Customer::name))}.
     * Declaring fields grants no operation by itself, and may come before or after the read declaration.
     * Another role that also grants the entity cannot re-expose a field this selection excludes.
     */
    public <TEntity> FoundgineRoleAuthorizationBuilder<TActor> fields(Class<TEntity> entityType,
            java.util.function.Consumer<FoundgineFieldSelectionBuilder<TEntity>> configure) {
        Objects.requireNonNull(configure, "configure");
        int index = findOrCreate(entityType);
        var builder = new FoundgineFieldSelectionBuilder<TEntity>(rules.get(index).fieldSelection());
        configure.accept(builder);
        rules.set(index, rules.get(index).withFieldSelection(builder.selection()));
        return this;
    }

    /** Associates a named capability with an entity grant. */
    public FoundgineRoleAuthorizationBuilder<TActor> capability(Class<?> entityType, String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Capability name is required.");
        int index = findOrCreate(entityType);
        AuthorizationRule rule = rules.get(index);
        var capabilities = new ArrayList<>(rule.capabilities());
        if (!capabilities.contains(name.trim())) capabilities.add(name.trim());
        rules.set(index, rule.withCapabilities(capabilities, rule.capabilityConditions()));
        return this;
    }

    /**
     * Associates a named capability whose conditions must hold: a capability-specific row predicate, a lifetime since
     * authentication and required evidence claims. The entity grant's row predicate still applies.
     * Declare a capability once per role and entity.
     */
    public <TEntity> FoundgineRoleAuthorizationBuilder<TActor> capability(Class<TEntity> entityType, String name,
            java.util.function.Consumer<FoundgineCapabilityBuilder<TActor, TEntity>> configure) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Capability name is required.");
        Objects.requireNonNull(configure, "configure");
        String trimmed = name.trim();
        int index = findOrCreate(entityType);
        AuthorizationRule rule = rules.get(index);
        if (rule.capabilities().contains(trimmed))
            throw new IllegalStateException("Capability '" + trimmed + "' is already declared on '" + entityType.getSimpleName() + "' for this role; declare it once, with its conditions.");
        var builder = new FoundgineCapabilityBuilder<TActor, TEntity>();
        configure.accept(builder);
        var capabilities = new ArrayList<>(rule.capabilities());
        capabilities.add(trimmed);
        var conditions = new ArrayList<>(rule.capabilityConditions());
        conditions.add(builder.build(trimmed));
        rules.set(index, rule.withCapabilities(capabilities, conditions));
        return this;
    }

    private FoundgineRoleAuthorizationBuilder<TActor> addOperation(Class<?> entityType, AuthorizationDeclarationIr.Operation operation) {
        int index = findOrCreate(entityType);
        AuthorizationRule rule = rules.get(index);
        var operations = new ArrayList<>(rule.operations());
        if (!operations.contains(operation)) operations.add(operation);
        rules.set(index, rule.withOperations(operations));
        return this;
    }

    private FoundgineRoleAuthorizationBuilder<TActor> addMember(Class<?> entityType, String member, AuthorizationDeclarationIr.Operation operation, boolean relationship) {
        int index = findOrCreate(entityType);
        AuthorizationRule rule = rules.get(index);
        var grants = new LinkedHashMap<String, AuthorizationDeclarationIr.MemberGrant>();
        (relationship ? rule.relationships() : rule.fields()).forEach(x -> grants.put(x.member(), x));
        var operations = new ArrayList<>(grants.containsKey(member) ? grants.get(member).operations() : List.of());
        if (!operations.contains(operation)) operations.add(operation);
        grants.put(member, new AuthorizationDeclarationIr.MemberGrant(member, operations));
        rules.set(index, relationship ? rule.withRelationships(List.copyOf(grants.values())) : rule.withFields(List.copyOf(grants.values())));
        return this;
    }

    private int findOrCreate(Class<?> entityType) {
        Objects.requireNonNull(entityType, "entityType");
        for (int i = 0; i < rules.size(); i++) if (rules.get(i).entityType() == entityType) return i;
        rules.add(new AuthorizationRule(entityType, true, null, List.of(), List.of(), List.of(), List.of(), List.of(), null));
        return rules.size() - 1;
    }

    private FoundgineRoleAuthorizationBuilder<TActor> add(Class<?> type, boolean nested, AuthorizationPredicate predicate, boolean replace) {
        Objects.requireNonNull(type, "entityType");
        int existing = -1;
        for (int i = 0; i < rules.size(); i++) if (rules.get(i).entityType() == type) { existing = i; break; }
        // fields(...)/capability(...) may come first; they create a placeholder without operations that the read completes.
        if (existing >= 0 && !replace && rules.get(existing).operations().isEmpty()) {
            rules.set(existing, rules.get(existing).completedByRead(nested, predicate));
            return this;
        }
        if (existing >= 0 && !replace)
            throw new IllegalStateException("Entity '" + type.getSimpleName() + "' is already declared for this role; use overrideRead(...) in an overlay.");
        AuthorizationRule rule = new AuthorizationRule(type, nested, predicate);
        if (existing >= 0) rules.set(existing, rule); else rules.add(rule);
        return this;
    }
}

