package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.FoundgineConfigurationContext;
import com.foundgine.core.semantic.configuration.PropertyReflection;
import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationOperationName;
import com.foundgine.core.abstractions.AuthorizationDecision;
import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.abstractions.RelationshipId;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Provider-independent authorization model compiled from a Foundgine fluent declaration. */
public final class FoundgineAuthorizationModel {
    // Tolerated difference between the identity provider's clock and ours for an authentication time slightly in the future.
    private static final java.time.Duration CLOCK_SKEW = java.time.Duration.ofMinutes(1);
    private final Map<String, ClaimBinding> claims;
    private final Map<String, List<AuthorizationRule>> roles;
    private final Map<Class<?>, String> entities;

    private FoundgineAuthorizationModel(Map<String, ClaimBinding> claims,
            Map<String, List<AuthorizationRule>> roles, Map<Class<?>, String> entities) {
        this.claims = Map.copyOf(claims);
        var copiedRoles = new LinkedHashMap<String, List<AuthorizationRule>>();
        roles.forEach((role, rules) -> copiedRoles.put(role, List.copyOf(rules)));
        this.roles = Map.copyOf(copiedRoles);
        this.entities = Map.copyOf(entities);
    }

    /** Creates the runtime authorization model from compiler-emitted IR without executing fluent configuration. */
    public static FoundgineAuthorizationModel fromGeneratedDeclaration(
            AuthorizationDeclarationIr declaration, Map<String, Class<?>> entityTypes) {
        Objects.requireNonNull(declaration, "declaration");
        Objects.requireNonNull(entityTypes, "entityTypes");
        declaration = declaration.resolveOverlays();
        List<String> errors = new ArrayList<>(declaration.validate());
        if (!errors.isEmpty()) throw new IllegalStateException("Generated Foundgine authorization declaration is invalid: " + String.join("; ", errors));
        Map<String, ClaimBinding> claims = new LinkedHashMap<>();
        for (AuthorizationDeclarationIr.Claim claim : declaration.claims()) {
            Class<?> type = switch (claim.scalarType()) {
                case STRING -> String.class;
                case INT32 -> Integer.class;
                case INT64 -> Long.class;
                case UUID -> UUID.class;
            };
            claims.put(claim.member(), new ClaimBinding(claim.member(), claim.claimName(), type));
        }
        Map<Class<?>, String> entities = new LinkedHashMap<>();
        for (AuthorizationDeclarationIr.Entity entity : declaration.entities()) {
            Class<?> type = entityTypes.get(entity.sourceType());
            if (type == null) errors.add("Generated authorization entity '" + entity.semanticId()
                    + "' requires application type '" + entity.sourceType() + "'.");
            else if (entities.putIfAbsent(type, entity.semanticId()) != null)
                errors.add("Generated authorization maps type '" + type.getSimpleName() + "' more than once.");
        }
        Map<String, List<AuthorizationRule>> roles = new LinkedHashMap<>();
        for (AuthorizationDeclarationIr.Role role : declaration.roles()) {
            List<AuthorizationRule> rules = new ArrayList<>();
            for (AuthorizationDeclarationIr.Grant grant : role.grants()) {
                AuthorizationDeclarationIr.Entity entity = declaration.entities().stream()
                        .filter(x -> x.semanticId().equals(grant.entityId())).findFirst().orElse(null);
                Class<?> type = entity == null ? null : entityTypes.get(entity.sourceType());
                if (type == null || grant.operations().isEmpty()) continue;
                if (grant.predicate() != null) validateGeneratedPredicate(grant.predicate(), claims, errors, role.name());
                // Conditions must reach the rule: dropping them would turn a conditional capability into a plain grant.
                List<CapabilityCondition> conditions = new ArrayList<>();
                for (AuthorizationDeclarationIr.CapabilityCondition condition : grant.capabilityConditions()) {
                    if (condition.predicate() != null) validateGeneratedPredicate(condition.predicate(), claims, errors, role.name());
                    conditions.add(new CapabilityCondition(condition.capability(),
                            condition.predicate() == null ? null : convertPredicate(condition.predicate()),
                            condition.maxAgeSeconds() == null ? null : java.time.Duration.ofSeconds(condition.maxAgeSeconds()),
                            condition.authTimeClaim(),
                            condition.evidence().stream().map(e -> new CapabilityEvidence(e.claimName(), e.value())).toList()));
                }
                // The selection must reach the rule: dropping it would widen the grant to every field.
                validateSelectionMembers(grant.fieldSelection(), type, entityTypes.values(), errors, role.name());
                rules.add(new AuthorizationRule(type, grant.scope() != AuthorizationDeclarationIr.Scope.ROOT,
                        grant.predicate() == null ? null : convertPredicate(grant.predicate()), grant.operations(), grant.fields(), grant.relationships(), grant.capabilities(), conditions,
                        grant.fieldSelection()));
            }
            roles.put(role.name(), List.copyOf(rules));
        }
        if (!errors.isEmpty()) throw new IllegalStateException("Generated Foundgine authorization declaration is invalid: " + String.join("; ", errors));
        return new FoundgineAuthorizationModel(claims, roles, entities);
    }

    private static void validateGeneratedPredicate(AuthorizationDeclarationIr.Predicate predicate,
            Map<String, ClaimBinding> claims, List<String> errors, String role) {
        if (predicate instanceof AuthorizationDeclarationIr.Actor actor && !claims.containsKey(actor.name()))
            errors.add("Role '" + role + "': actor member '" + actor.name() + "' has no generated claim binding.");
        else if (predicate instanceof AuthorizationDeclarationIr.Equal value) {
            validateGeneratedPredicate(value.left(), claims, errors, role);
            validateGeneratedPredicate(value.right(), claims, errors, role);
        } else if (predicate instanceof AuthorizationDeclarationIr.NotEqual value) {
            validateGeneratedPredicate(value.left(), claims, errors, role);
            validateGeneratedPredicate(value.right(), claims, errors, role);
        } else if (predicate instanceof AuthorizationDeclarationIr.And value) {
            validateGeneratedPredicate(value.left(), claims, errors, role);
            validateGeneratedPredicate(value.right(), claims, errors, role);
        } else if (predicate instanceof AuthorizationDeclarationIr.Or value) {
            validateGeneratedPredicate(value.left(), claims, errors, role);
            validateGeneratedPredicate(value.right(), claims, errors, role);
        } else if (predicate instanceof AuthorizationDeclarationIr.Not value)
            validateGeneratedPredicate(value.operand(), claims, errors, role);
    }

    private static AuthorizationPredicate convertPredicate(AuthorizationDeclarationIr.Predicate predicate) {
        if (predicate instanceof AuthorizationDeclarationIr.Constant value) return AuthorizationPredicate.constant(Boolean.toString(value.value()));
        if (predicate instanceof AuthorizationDeclarationIr.Actor value)
            return AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("user"), value.name());
        if (predicate instanceof AuthorizationDeclarationIr.Resource value)
            return AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), value.name());
        if (predicate instanceof AuthorizationDeclarationIr.Equal value)
            return AuthorizationPredicate.equal(convertPredicate(value.left()), convertPredicate(value.right()));
        if (predicate instanceof AuthorizationDeclarationIr.NotEqual value)
            return AuthorizationPredicate.notEqual(convertPredicate(value.left()), convertPredicate(value.right()));
        if (predicate instanceof AuthorizationDeclarationIr.And value)
            return AuthorizationPredicate.and(convertPredicate(value.left()), convertPredicate(value.right()));
        if (predicate instanceof AuthorizationDeclarationIr.Or value)
            return AuthorizationPredicate.or(convertPredicate(value.left()), convertPredicate(value.right()));
        if (predicate instanceof AuthorizationDeclarationIr.Not value) return AuthorizationPredicate.not(convertPredicate(value.operand()));
        throw new IllegalArgumentException("Unsupported generated authorization predicate: " + predicate);
    }

    public Set<String> roles() { return roles.keySet(); }
    public List<String> readableEntities(String role) {
        return roles.getOrDefault(role, List.of()).stream()
                .map(rule -> entities.get(rule.entityType())).filter(Objects::nonNull).distinct().toList();
    }
    public List<String> rootRoles(String entityName) {
        return roles.entrySet().stream()
                .filter(entry -> entry.getValue().stream().anyMatch(rule -> !rule.nested()
                        && entityName.equals(entities.get(rule.entityType()))))
                .map(Map.Entry::getKey).toList();
    }

    /** Projects configured claims only from a principal marked authenticated by the host adapter. */
    public ExecutionContext createExecutionContext(AuthorizationIdentity identity) {
        var values = new LinkedHashMap<String, Object>();
        if (identity != null && identity.authenticated()) {
            for (ClaimBinding binding : claims.values()) {
                Object parsed = parse(identity.claims().get(binding.claimName()), binding.type());
                if (parsed != null) values.put("user." + binding.member(), parsed);
            }
        }
        return new ExecutionContext(Map.copyOf(values));
    }

    /** Returns the first missing or malformed claim required by one of the identity's active role rules. */
    public String missingClaimError(AuthorizationIdentity identity) {
        if (identity == null || !identity.authenticated()) return null;
        for (var role : identity.roles()) {
            for (AuthorizationRule rule : roles.getOrDefault(role, List.of())) {
                if (rule.predicate() == null) continue;
                for (String member : contextMembers(rule.predicate())) {
                    ClaimBinding binding = claims.get(member);
                    if (binding == null || parse(identity.claims().get(binding.claimName()), binding.type()) == null)
                        return "A valid '" + (binding == null ? member : binding.claimName()) + "' claim is required for role '" + role + "'.";
                }
            }
        }
        return null;
    }

    public ISemanticAuthorizationPolicy createPolicy(Supplier<AuthorizationIdentity> identityAccessor) {
        return createPolicy(identityAccessor, java.time.Clock.systemUTC());
    }

    /** As {@link #createPolicy(Supplier)} with a clock for capability lifetimes. */
    public ISemanticAuthorizationPolicy createPolicy(Supplier<AuthorizationIdentity> identityAccessor, java.time.Clock clock) {
        Objects.requireNonNull(identityAccessor, "identityAccessor");
        Objects.requireNonNull(clock, "clock");
        return new ISemanticAuthorizationPolicy() {
            private List<AuthorizationRule> rules(EntityId id) {
                AuthorizationIdentity identity = identityAccessor.get();
                if (identity == null || !identity.authenticated()) return List.of();
                var result = new ArrayList<AuthorizationRule>();
                for (String role : identity.roles()) {
                    for (AuthorizationRule rule : roles.getOrDefault(role, List.of())) {
                        String entityName = entities.get(rule.entityType());
                        if (entityName != null && EntityId.create(entityName).equals(id)) result.add(rule);
                    }
                }
                return result;
            }

            private boolean has(AuthorizationRule rule, AuthorizationDeclarationIr.Operation operation) { return rule.operations().contains(operation); }
            private boolean memberAllowed(EntityId id, long memberId, List<AuthorizationDeclarationIr.MemberGrant> grants, AuthorizationDeclarationIr.Operation operation, boolean relationship) {
                if (grants.isEmpty()) return true;
                // Member grants narrow per operation family: a write-only grant must not make other fields unreadable.
                boolean writeFamily = operation == AuthorizationDeclarationIr.Operation.CREATE || operation == AuthorizationDeclarationIr.Operation.UPDATE;
                if (grants.stream().noneMatch(g -> g.operations().stream().anyMatch(op -> writeFamily
                        ? (op == AuthorizationDeclarationIr.Operation.CREATE || op == AuthorizationDeclarationIr.Operation.UPDATE)
                        : op == operation))) return true;
                String entityName = entities.entrySet().stream().filter(e -> EntityId.create(e.getValue()).equals(id)).map(e -> e.getValue()).findFirst().orElse(null);
                if (entityName == null) return false;
                return grants.stream().anyMatch(g -> g.operations().contains(operation) &&
                        (relationship ? RelationshipId.create(entityName, g.member()).value() : FieldId.create(entityName, g.member()).value()) == memberId);
            }
            @Override public boolean canAccessEntity(EntityId id) { return rules(id).stream().anyMatch(r -> has(r, AuthorizationDeclarationIr.Operation.READ)); }
            @Override public boolean canWriteEntity(EntityId id) { return rules(id).stream().anyMatch(r -> has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE) || has(r, AuthorizationDeclarationIr.Operation.DELETE)); }
            @Override public boolean canAccessField(EntityId id, FieldId field) {
                var grants = rules(id).stream().filter(r -> has(r, AuthorizationDeclarationIr.Operation.READ)).toList();
                return !grants.isEmpty() && grants.stream().allMatch(r -> selectionAllows(id, field, r.fieldSelection())
                        && memberAllowed(id, field.value(), r.fields(), AuthorizationDeclarationIr.Operation.READ, false));
            }
            @Override public boolean canWriteField(EntityId id, FieldId field) {
                var grants = rules(id).stream().filter(r -> has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE)).toList();
                return !grants.isEmpty() && grants.stream().allMatch(r -> selectionAllows(id, field, r.fieldSelection())
                        && (memberAllowed(id, field.value(), r.fields(), AuthorizationDeclarationIr.Operation.CREATE, false) || memberAllowed(id, field.value(), r.fields(), AuthorizationDeclarationIr.Operation.UPDATE, false)));
            }
            /**
             * Every grant that applies must allow the field, so another role cannot re-expose an excluded one. A listed member
             * matches the field under either spelling of its name ({@code Email} or {@code email}), because the field id depends
             * on the model's field naming and a selection must never miss the field it names.
             */
            private boolean selectionAllows(EntityId id, FieldId field, AuthorizationDeclarationIr.FieldSelection selection) {
                if (selection == null) return true;
                String entityName = entities.values().stream().filter(value -> EntityId.create(value).equals(id)).findFirst().orElse(null);
                if (entityName == null) return false;
                boolean listed = selection.except().stream().anyMatch(member ->
                        FieldId.create(entityName, member).equals(field)
                                || FieldId.create(entityName, AuthorizationMemberNames.declared(member)).equals(field));
                return (selection.mode() == AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL) != listed;
            }
            @Override public boolean canAccessRelationship(EntityId id, RelationshipId relationship) {
                var grants = rules(id).stream().filter(r -> has(r, AuthorizationDeclarationIr.Operation.READ)).toList();
                return !grants.isEmpty() && grants.stream().allMatch(r -> memberAllowed(id, relationship.value(), r.relationships(), AuthorizationDeclarationIr.Operation.READ, true));
            }
            @Override public boolean canWriteRelationship(EntityId id, RelationshipId relationship) {
                var grants = rules(id).stream().filter(r -> has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE)).toList();
                return !grants.isEmpty() && grants.stream().allMatch(r -> memberAllowed(id, relationship.value(), r.relationships(), AuthorizationDeclarationIr.Operation.CREATE, true) || memberAllowed(id, relationship.value(), r.relationships(), AuthorizationDeclarationIr.Operation.UPDATE, true));
            }
            @Override public AuthorizationDecision getEntityAccess(EntityId id, AuthorizationOperation op, AuthorizationOperationName name) {
                AuthorizationDecision coarse = getEntityAccess(id, op);
                if (!coarse.isAllowed() || name == null) return coarse;
                boolean granted = rules(id).stream().anyMatch(r -> (op == AuthorizationOperation.READ ? has(r, AuthorizationDeclarationIr.Operation.READ) :
                        has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE) || has(r, AuthorizationDeclarationIr.Operation.DELETE))
                        && r.capabilities().contains(name.value()));
                if (!granted) return AuthorizationDecision.DENIED;

                // Expiry and evidence are checked per granting role; any role whose conditions hold can supply the capability.
                AuthorizationIdentity identity = identityAccessor.get();
                java.time.Instant now = clock.instant();
                var effective = rules(id).stream().filter(r -> r.capabilities().contains(name.value())
                        && (op == AuthorizationOperation.READ ? has(r, AuthorizationDeclarationIr.Operation.READ)
                            : has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE) || has(r, AuthorizationDeclarationIr.Operation.DELETE))
                        && conditionsHold(identity, r, name.value(), now)).toList();
                if (effective.isEmpty()) return AuthorizationDecision.DENIED;

                // Named capabilities inherit the active entity predicate. A role's capability
                // must not widen a customer/tenant-scoped entity grant into an unrestricted action.
                // A capability-specific predicate narrows it further.
                AuthorizationPredicate entityPredicate = capabilityPredicate(id);
                AuthorizationPredicate narrowing = capabilitySpecificPredicate(identity, effective, name.value());
                AuthorizationPredicate predicate = entityPredicate == null ? narrowing
                        : narrowing == null ? entityPredicate : AuthorizationPredicate.and(entityPredicate, narrowing);
                return predicate == null ? AuthorizationDecision.ALLOWED : AuthorizationDecision.conditional(predicate);
            }

            private CapabilityCondition conditionFor(AuthorizationRule rule, String capability) {
                return rule.capabilityConditions().stream().filter(c -> c.name().equals(capability)).findFirst().orElse(null);
            }

            /** Evidence and lifetime of a capability on one grant. Anything missing, malformed or stale fails closed. */
            private boolean conditionsHold(AuthorizationIdentity identity, AuthorizationRule rule, String capability, java.time.Instant now) {
                CapabilityCondition condition = conditionFor(rule, capability);
                if (condition == null) return true;
                if (identity == null || !identity.authenticated()) return false;
                for (CapabilityEvidence requirement : condition.evidence()) {
                    String single = identity.claims().get(requirement.claimName());
                    var many = identity.multiValuedClaims().getOrDefault(requirement.claimName(), Set.<String>of());
                    boolean present = requirement.value() == null
                            ? single != null || !many.isEmpty()
                            : requirement.value().equals(single) || many.contains(requirement.value());
                    if (!present) return false;
                }
                if (condition.maxAge() == null) return true;
                String raw = identity.claims().get(condition.authTimeClaim());
                if (raw == null) return false;
                java.time.Instant authenticatedAt;
                try { authenticatedAt = java.time.Instant.ofEpochSecond(Long.parseLong(raw)); }
                catch (NumberFormatException | java.time.DateTimeException invalid) { return false; }
                java.time.Duration age = java.time.Duration.between(authenticatedAt, now);
                return age.compareTo(CLOCK_SKEW.negated()) >= 0 && age.compareTo(condition.maxAge()) <= 0;
            }

            /**
             * The capability-specific row predicate across the grants that currently supply the capability. Grants are
             * alternatives (OR); a grant without one leaves the capability unrestricted by this layer. A grant whose
             * predicate needs a claim the identity lacks contributes a false predicate.
             */
            private AuthorizationPredicate capabilitySpecificPredicate(AuthorizationIdentity identity, List<AuthorizationRule> grants, String capability) {
                AuthorizationPredicate combined = null;
                for (AuthorizationRule rule : grants) {
                    CapabilityCondition condition = conditionFor(rule, capability);
                    AuthorizationPredicate next = condition == null ? null : condition.predicate();
                    if (next == null) return null;
                    for (String member : contextMembers(next)) {
                        ClaimBinding binding = claims.get(member);
                        if (identity == null || binding == null || parse(identity.claims().get(binding.claimName()), binding.type()) == null) {
                            next = AuthorizationPredicate.constant("false");
                            break;
                        }
                    }
                    combined = combined == null ? next : AuthorizationPredicate.or(combined, next);
                }
                return combined;
            }

            private AuthorizationPredicate capabilityPredicate(EntityId id) {
                AuthorizationIdentity identity = identityAccessor.get();
                if (identity == null || !identity.authenticated()) return null;
                AuthorizationPredicate combined = null;
                for (AuthorizationRule rule : rules(id)) {
                    if (rule.predicate() == null) continue;
                    AuthorizationPredicate next = rule.predicate();
                    for (String member : contextMembers(next)) {
                        ClaimBinding binding = claims.get(member);
                        if (binding == null || parse(identity.claims().get(binding.claimName()), binding.type()) == null) {
                            next = AuthorizationPredicate.constant("false");
                            break;
                        }
                    }
                    combined = combined == null ? next : AuthorizationPredicate.and(combined, next);
                }
                return combined;
            }

            @Override public AuthorizationPredicate getPredicate(EntityId id, AuthorizationOperation operation) {
                if (operation != AuthorizationOperation.READ) return null;
                AuthorizationIdentity identity = identityAccessor.get();
                AuthorizationPredicate combined = null;
                for (AuthorizationRule rule : rules(id)) {
                    if (rule.predicate() == null) continue; // unrestricted grants do not widen another active role
                    AuthorizationPredicate next = rule.predicate();
                    for (String member : contextMembers(next)) {
                        ClaimBinding binding = claims.get(member);
                        if (binding == null || parse(identity.claims().get(binding.claimName()), binding.type()) == null) {
                            next = AuthorizationPredicate.constant("false");
                            break;
                        }
                    }
                    combined = combined == null ? next : AuthorizationPredicate.and(combined, next);
                }
                return combined;
            }
        };
    }

    public static FoundgineAuthorizationModel compile(FoundgineConfigurationContext context) {
        AuthorizationDefinition definition = context.feature(AuthorizationDefinition.class);
        if (definition == null) throw new IllegalStateException("No authorization declaration exists on this model.");
        var entities = new LinkedHashMap<Class<?>, String>();
        entities.putAll(context.semanticEntityNames());

        var errors = new ArrayList<String>();
        definition.claims.values().forEach(binding -> {
            Class<?> type = PropertyReflection.box(binding.type());
            if (type != String.class && type != Integer.class && type != Long.class && type != UUID.class)
                errors.add("Claim '" + binding.claimName() + "' has unsupported type '" + type.getSimpleName() + "'.");
        });
        definition.roles.forEach((role, rules) -> rules.forEach(rule -> {
            if (!entities.containsKey(rule.entityType())) errors.add("Role '" + role + "' references unconfigured entity '" + rule.entityType().getSimpleName() + "'.");
            validateSelectionMembers(rule.fieldSelection(), rule.entityType(), errors, role);
            var semantic = context.relationships(rule.entityType());
            if (semantic != null && rule.fieldSelection() != null)
                for (String member : rule.fieldSelection().except())
                    if (semantic.stream().anyMatch(r -> AuthorizationMemberNames.semantic(r.navigation()).equals(member)))
                        errors.add("Role '" + role + "', entity '" + rule.entityType().getSimpleName() + "': '" + member + "' is a relationship; field selection applies to fields only.");
            if (rule.predicate() != null) {
                for (String member : contextMembers(rule.predicate()))
                    if (!definition.claims.containsKey(member)) errors.add("Role '" + role + "': actor member '" + member + "' has no claim binding.");
            }
            var semanticModel = context.relationships(rule.entityType());
            if (semanticModel != null) {
                for (var relationshipGrant : rule.relationships()) {
                    boolean exists = semanticModel.stream().anyMatch(relationship ->
                            relationship.name() != null
                                    ? relationshipGrant.member().equals(relationship.name())
                                    // Property-reference grants store the semantic (capitalized) name; named grants on a
                                    // relationship declared by string (hasMany("inventory", ...)) store it as written.
                                    : relationshipGrant.member().equals(relationship.navigation())
                                            || relationshipGrant.member().equals(AuthorizationMemberNames.semantic(relationship.navigation())));
                    if (!exists) errors.add("Role '" + role + "', entity '" + rule.entityType().getSimpleName()
                            + "': relationship grant '" + relationshipGrant.member() + "' is not declared by the semantic model.");
                }
            }
            for (CapabilityCondition condition : rule.capabilityConditions()) {
                if (condition.predicate() == null) continue;
                for (String member : contextMembers(condition.predicate()))
                    if (!definition.claims.containsKey(member))
                        errors.add("Role '" + role + "', capability '" + condition.name() + "': actor member '" + member + "' has no claim binding.");
            }
        }));
        if (!errors.isEmpty()) throw new IllegalStateException("Foundgine authorization configuration is invalid: " + String.join("; ", errors));
        return new FoundgineAuthorizationModel(definition.claims, definition.roles, entities);
    }

    // Generated declarations do not carry provider metadata. Detect relationship-valued members from the supplied
    // entity type map as well, so a generated field selection cannot silently treat a navigation as a scalar.
    private static void validateSelectionMembers(AuthorizationDeclarationIr.FieldSelection selection, Class<?> entityType,
            java.util.Collection<Class<?>> entityTypes, List<String> errors, String role) {
        if (selection == null) return;
        for (String member : selection.except()) {
            if (!AuthorizationMemberNames.existsOn(entityType, member)) {
                errors.add("Role '" + role + "', entity '" + entityType.getSimpleName() + "': field selection member '" + member + "' does not exist.");
                continue;
            }
            if (isRelationshipMember(entityType, member, entityTypes))
                errors.add("Role '" + role + "', entity '" + entityType.getSimpleName() + "': '" + member + "' is a relationship; field selection applies to fields only.");
        }
    }

    private static boolean isRelationshipMember(Class<?> owner, String semanticMember, java.util.Collection<Class<?>> entityTypes) {
        String declared = AuthorizationMemberNames.declared(semanticMember);
        for (Class<?> current = owner; current != null && current != Object.class; current = current.getSuperclass()) {
            for (var field : current.getDeclaredFields()) {
                if (!AuthorizationMemberNames.semantic(field.getName()).equals(semanticMember)) continue;
                if (hasRelationshipAnnotation(field) || isRelationshipType(field.getType(), entityTypes)) return true;
                if (field.getGenericType() instanceof java.lang.reflect.ParameterizedType parameterized)
                    for (java.lang.reflect.Type argument : parameterized.getActualTypeArguments())
                        if (argument instanceof Class<?> candidate && !isScalarType(candidate)) return true;
            }
        }
        for (var method : owner.getMethods()) {
            if (method.getParameterCount() != 0 || method.getDeclaringClass() == Object.class) continue;
            String name = method.getName();
            if (!(name.equals(semanticMember) || name.equals(declared) || name.equalsIgnoreCase(semanticMember))) continue;
            if (hasRelationshipAnnotation(method) || isRelationshipType(method.getReturnType(), entityTypes)) return true;
            if (method.getGenericReturnType() instanceof java.lang.reflect.ParameterizedType parameterized)
                for (java.lang.reflect.Type argument : parameterized.getActualTypeArguments())
                    if (argument instanceof Class<?> candidate && !isScalarType(candidate)) return true;
        }
        return false;
    }

    private static boolean isRelationshipType(Class<?> candidate, java.util.Collection<Class<?>> entityTypes) {
        return isEntityType(candidate, entityTypes)
                || candidate.isArray()
                || java.util.Collection.class.isAssignableFrom(candidate)
                || java.util.Map.class.isAssignableFrom(candidate);
    }

    private static boolean hasRelationshipAnnotation(java.lang.reflect.AnnotatedElement element) {
        for (var annotation : element.getAnnotations())
            if (annotation.annotationType().getSimpleName().equals("FoundgineRelationship")) return true;
        return false;
    }

    private static boolean isScalarType(Class<?> type) {
        return type.isPrimitive() || type.isEnum() || type == String.class || type == Boolean.class
                || type == Character.class || Number.class.isAssignableFrom(type) || type == UUID.class
                || type.getName().startsWith("java.time.");
    }

    private static boolean isEntityType(Class<?> candidate, java.util.Collection<Class<?>> entityTypes) {
        return entityTypes.stream().anyMatch(type -> type == candidate);
    }

    // A misspelled excluded field would silently stay visible, so every named member must exist on the entity.
    private static void validateSelectionMembers(AuthorizationDeclarationIr.FieldSelection selection, Class<?> entityType, List<String> errors, String role) {
        if (selection == null) return;
        for (String member : selection.except())
            if (!AuthorizationMemberNames.existsOn(entityType, member))
                errors.add("Role '" + role + "', entity '" + entityType.getSimpleName() + "': field selection member '" + member + "' does not exist.");
    }

    private static Object parse(String raw, Class<?> declaredType) {
        if (raw == null) return null;
        Class<?> type = PropertyReflection.box(declaredType);
        try {
            if (type == String.class) return raw;
            if (type == Integer.class) return Integer.valueOf(raw);
            if (type == Long.class) return Long.valueOf(raw);
            if (type == UUID.class) return UUID.fromString(raw);
        } catch (IllegalArgumentException invalid) { return null; }
        return null;
    }

    private static List<String> contextMembers(AuthorizationPredicate predicate) {
        var result = new ArrayList<String>();
        collectContextMembers(predicate, result);
        return result.stream().distinct().toList();
    }
    private static void collectContextMembers(AuthorizationPredicate node, List<String> result) {
        if (node.kind() == com.foundgine.core.abstractions.AuthorizationPredicateKind.MEMBER_ACCESS
                && node.left() != null
                && node.left().kind() == com.foundgine.core.abstractions.AuthorizationPredicateKind.CONTEXT_PARAMETER)
            result.add(node.name());
        if (node.left() != null) collectContextMembers(node.left(), result);
        if (node.right() != null) collectContextMembers(node.right(), result);
    }
}
