package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.MemberRef;
import com.foundgine.core.semantic.configuration.PropertyRef;
import com.foundgine.core.semantic.configuration.PropertyReflection;
import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Declares trusted actor claim bindings and role grants for a Foundgine model. */
public final class FoundgineAuthorizationBuilder<TActor> {
    private final AuthorizationDefinition definition;

    FoundgineAuthorizationBuilder(AuthorizationDefinition definition) {
        this.definition = definition;
    }

    /** Binds an actor property to a claim on the authenticated principal. */
    public FoundgineAuthorizationBuilder<TActor> claim(PropertyRef<TActor, ?> actorProperty, String claimName) {
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("Claim name is required.");
        MemberRef member = PropertyReflection.resolve(actorProperty);
        String semanticMember = AuthorizationMemberNames.semantic(member.name());
        if (definition.claims.putIfAbsent(semanticMember, new ClaimBinding(semanticMember, claimName.trim(), member.type())) != null)
            throw new IllegalStateException("Actor member '" + semanticMember + "' already has a claim binding.");
        return this;
    }

    /**
     * Narrows reads of {@code entityType} to the values of a claim (comma separated, or repeated). An identity without
     * the claim is not narrowed; a claim with no values denies every row. It can only remove rows, never grant them,
     * and it applies to every role. The member must be String, int, long or UUID.
     */
    public <TEntity> FoundgineAuthorizationBuilder<TActor> claimScope(
            Class<TEntity> entityType, String claimName, PropertyRef<TEntity, ?> member) {
        return claimScope(entityType, claimName, member, FoundgineAuthorizationModel.DEFAULT_MAX_SCOPE_VALUES);
    }

    /** As {@link #claimScope(Class, String, PropertyRef)} with an explicit maximum number of values. */
    public <TEntity> FoundgineAuthorizationBuilder<TActor> claimScope(
            Class<TEntity> entityType, String claimName, PropertyRef<TEntity, ?> member, int maxValues) {
        Objects.requireNonNull(entityType, "entityType");
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("Claim name is required.");
        if (maxValues < 1) throw new IllegalArgumentException("A claim scope must allow at least one value.");
        String semanticMember = AuthorizationMemberNames.semantic(PropertyReflection.resolve(member).name());
        FoundgineAuthorizationModel.scopeMemberType(entityType, semanticMember, claimName.trim());
        var scope = new ClaimScopeDefinition(entityType, claimName.trim(), semanticMember, maxValues);
        if (definition.claimScopes.stream().anyMatch(x ->
                x.entityType() == scope.entityType() && x.claimName().equals(scope.claimName())))
            throw new IllegalStateException("Claim scope '" + scope.claimName() + "' is already declared on '" + entityType.getSimpleName() + "'.");
        definition.claimScopes.add(scope);
        return this;
    }

    /** Denies every write while the identity carries this claim value (compared ignoring case). */
    public FoundgineAuthorizationBuilder<TActor> readOnlyWhen(String claimName, String value) {
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("Claim name is required.");
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Claim value is required.");
        definition.readOnlyClaims.add(new ReadOnlyDefinition(claimName.trim(), value));
        return this;
    }

    /** Starts or extends the declaration for one role. */
    public FoundgineRoleAuthorizationBuilder<TActor> role(String role) {
        if (role == null || role.isBlank()) throw new IllegalArgumentException("Role is required.");
        String key = role.trim();
        return new FoundgineRoleAuthorizationBuilder<>(definition.roles.computeIfAbsent(key, ignored -> new ArrayList<>()));
    }
}



final class AuthorizationMemberNames {
    private AuthorizationMemberNames() {}
    static String semantic(String value) {
        return value == null || value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }
    /** The member spelled as declared in Java when the semantic name was derived by capitalizing its first letter. */
    static String declared(String semanticMember) {
        return semanticMember == null || semanticMember.isEmpty() ? semanticMember
                : Character.toLowerCase(semanticMember.charAt(0)) + semanticMember.substring(1);
    }
    /** The declared type of the property (field or accessor) whose semantic name is {@code semanticMember}, or null. */
    static Class<?> typeOf(Class<?> type, String semanticMember) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass())
            for (var field : c.getDeclaredFields())
                if (!field.isSynthetic() && semantic(field.getName()).equals(semanticMember)) return field.getType();
        for (var method : type.getMethods()) {
            if (method.getDeclaringClass() == Object.class || method.getParameterCount() != 0 ||
                    method.getReturnType() == void.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())) continue;
            if (semantic(PropertyReflection.propertyName(method.getName())).equals(semanticMember)) return method.getReturnType();
        }
        return null;
    }
    /** Whether the type has a property (accessor or field) whose semantic name is {@code semanticMember}. */
    static boolean existsOn(Class<?> type, String semanticMember) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields())
                if (!field.isSynthetic() && semantic(field.getName()).equals(semanticMember)) return true;
        }
        for (var method : type.getMethods()) {
            if (method.getDeclaringClass() == Object.class || method.getParameterCount() != 0 || method.getReturnType() == void.class) continue;
            if (java.lang.reflect.Modifier.isStatic(method.getModifiers())) continue;
            if (semantic(PropertyReflection.propertyName(method.getName())).equals(semanticMember)) return true;
        }
        return false;
    }
}

record ClaimBinding(String member, String claimName, Class<?> type) {}
record ClaimScopeDefinition(Class<?> entityType, String claimName, String member, int maxValues) {}
record ReadOnlyDefinition(String claimName, String value) {}
record AuthorizationRule(Class<?> entityType, boolean nested, AuthorizationPredicate predicate,
        List<AuthorizationDeclarationIr.Operation> operations,
        List<AuthorizationDeclarationIr.MemberGrant> fields,
        List<AuthorizationDeclarationIr.MemberGrant> relationships,
        List<String> capabilities,
        List<CapabilityCondition> capabilityConditions,
        AuthorizationDeclarationIr.FieldSelection fieldSelection) {
    AuthorizationRule(Class<?> entityType, boolean nested, AuthorizationPredicate predicate) {
        this(entityType, nested, predicate, List.of(AuthorizationDeclarationIr.Operation.READ), List.of(), List.of(), List.of(), List.of(), null);
    }
    AuthorizationRule {
        operations = List.copyOf(operations); fields = List.copyOf(fields); relationships = List.copyOf(relationships);
        capabilities = List.copyOf(capabilities); capabilityConditions = List.copyOf(capabilityConditions);
    }
    // Copies go through these so a newly added component can never be dropped by a positional copy.
    AuthorizationRule withOperations(List<AuthorizationDeclarationIr.Operation> value) {
        return new AuthorizationRule(entityType, nested, predicate, value, fields, relationships, capabilities, capabilityConditions, fieldSelection);
    }
    AuthorizationRule withFields(List<AuthorizationDeclarationIr.MemberGrant> value) {
        return new AuthorizationRule(entityType, nested, predicate, operations, value, relationships, capabilities, capabilityConditions, fieldSelection);
    }
    AuthorizationRule withRelationships(List<AuthorizationDeclarationIr.MemberGrant> value) {
        return new AuthorizationRule(entityType, nested, predicate, operations, fields, value, capabilities, capabilityConditions, fieldSelection);
    }
    AuthorizationRule withCapabilities(List<String> names, List<CapabilityCondition> conditions) {
        return new AuthorizationRule(entityType, nested, predicate, operations, fields, relationships, names, conditions, fieldSelection);
    }
    AuthorizationRule withFieldSelection(AuthorizationDeclarationIr.FieldSelection value) {
        return new AuthorizationRule(entityType, nested, predicate, operations, fields, relationships, capabilities, capabilityConditions, value);
    }
    /** Completes a placeholder created by an earlier fields(...)/capability(...) call with the entity's read declaration. */
    AuthorizationRule completedByRead(boolean nested, AuthorizationPredicate predicate) {
        return new AuthorizationRule(entityType, nested, predicate, List.of(AuthorizationDeclarationIr.Operation.READ),
                fields, relationships, capabilities, capabilityConditions, fieldSelection);
    }
}
final class AuthorizationDefinition {
    final Class<?> actorType;
    final Map<String, ClaimBinding> claims = new LinkedHashMap<>();
    final Map<String, List<AuthorizationRule>> roles = new LinkedHashMap<>();
    final List<ClaimScopeDefinition> claimScopes = new ArrayList<>();
    final List<ReadOnlyDefinition> readOnlyClaims = new ArrayList<>();
    AuthorizationDefinition(Class<?> actorType) { this.actorType = actorType; }
}

