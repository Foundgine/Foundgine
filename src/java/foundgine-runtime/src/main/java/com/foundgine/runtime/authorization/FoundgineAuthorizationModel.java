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
import com.foundgine.core.semantic.authorization.IExplicitNamedOperationPolicy;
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
    private final List<ClaimScopeDefinition> claimScopes;
    private final List<ReadOnlyDefinition> readOnlyClaims;
    private final Set<Class<?>> declaredTypes;
    public static final int DEFAULT_MAX_SCOPE_VALUES = 64;

    private FoundgineAuthorizationModel(Map<String, ClaimBinding> claims,
            Map<String, List<AuthorizationRule>> roles, Map<Class<?>, String> entities) {
        this(claims, roles, entities, List.of(), List.of(), Set.of());
    }

    private FoundgineAuthorizationModel(Map<String, ClaimBinding> claims,
            Map<String, List<AuthorizationRule>> roles, Map<Class<?>, String> entities,
            List<ClaimScopeDefinition> claimScopes, List<ReadOnlyDefinition> readOnlyClaims, Set<Class<?>> declaredTypes) {
        this.claimScopes = List.copyOf(claimScopes);
        this.readOnlyClaims = List.copyOf(readOnlyClaims);
        this.declaredTypes = Set.copyOf(declaredTypes);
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
                            condition.evidence().stream().map(e -> new CapabilityEvidence(e.claimName(), e.value(), e.pattern(), e.minLength(), e.maxLength())).toList()));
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
        return new FoundgineAuthorizationModel(claims, roles, entities, List.of(), List.of(),
                new java.util.HashSet<>(entityTypes.values()));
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

    /** Claim names that narrow reads and named operations through claimScope, ordered by name. */
    public List<String> scopeClaims() {
        return claimScopes.stream().map(ClaimScopeDefinition::claimName).distinct().sorted().toList();
    }

    /** Claim names that make a caller read-only through readOnlyWhen, ordered by name. */
    public List<String> readOnlyClaims() {
        return readOnlyClaims.stream().map(ReadOnlyDefinition::claimName).distinct().sorted().toList();
    }

    /** Claim names required as evidence by any role's named operations, ordered by name. */
    public List<String> evidenceClaims() {
        return allEvidence().map(CapabilityEvidence::claimName).distinct().sorted().toList();
    }

    private java.util.stream.Stream<CapabilityEvidence> allEvidence() {
        return roles.values().stream().flatMap(List::stream).flatMap(rule -> rule.capabilityConditions().stream())
                .flatMap(condition -> condition.evidence().stream());
    }

    /** Returns a new model that also narrows reads of an entity by a claim. */
    public FoundgineAuthorizationModel withClaimScope(Class<?> entityType, String claimName, String member, int maxValues) {
        Objects.requireNonNull(entityType, "entityType");
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("Claim name is required.");
        if (member == null || member.isBlank()) throw new IllegalArgumentException("Member is required.");
        if (!entities.containsKey(entityType) && !declaredTypes.contains(entityType))
            throw new IllegalStateException("Claim scope '" + claimName + "' targets '" + entityType.getSimpleName() + "', which is not a semantic entity.");
        if (maxValues < 1) throw new IllegalArgumentException("A claim scope must allow at least one value.");
        scopeMemberType(entityType, member, claimName);
        var scopes = new ArrayList<>(claimScopes);
        scopes.add(new ClaimScopeDefinition(entityType, claimName, member, maxValues));
        return new FoundgineAuthorizationModel(claims, roles, entities, scopes, readOnlyClaims, declaredTypes);
    }

    /** Returns a new model that denies writes while an identity carries the given claim value. */
    public FoundgineAuthorizationModel withReadOnlyWhen(String claimName, String value) {
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("Claim name is required.");
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Claim value is required.");
        var rules = new ArrayList<>(readOnlyClaims);
        rules.add(new ReadOnlyDefinition(claimName, value));
        return new FoundgineAuthorizationModel(claims, roles, entities, claimScopes, rules, declaredTypes);
    }

    static Class<?> scopeMemberType(Class<?> entityType, String member, String claim) {
        Class<?> raw = AuthorizationMemberNames.typeOf(entityType, member);
        if (raw == null) throw new IllegalStateException("Claim scope '" + claim + "': '" + entityType.getSimpleName() + "' has no member '" + member + "'.");
        Class<?> type = PropertyReflection.box(raw);
        if (type != String.class && type != Integer.class && type != Long.class && type != UUID.class)
            throw new IllegalStateException("Claim scope '" + claim + "': member '" + member + "' has unsupported type '" + type.getSimpleName() + "'; use String, int, long or UUID.");
        return type;
    }

    private static final java.util.regex.Pattern CANONICAL_UUID =
            java.util.regex.Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static Object parseScopeValue(Class<?> type, String raw) {
        try {
            if (type == String.class) return raw.isEmpty() ? null : raw;
            if (type == Integer.class) {
                if (!raw.matches("[0-9]+")) return null;
                int value = Integer.parseInt(raw);
                return value > 0 ? value : null;
            }
            if (type == Long.class) {
                if (!raw.matches("[0-9]+")) return null;
                long value = Long.parseLong(raw);
                return value > 0 ? value : null;
            }
            if (type == UUID.class) return CANONICAL_UUID.matcher(raw).matches() ? UUID.fromString(raw) : null;
        } catch (NumberFormatException overflow) { return null; }
        return null;
    }

    private static String scopeFormat(Class<?> type) {
        return type == UUID.class ? "Must be a comma-separated list of GUIDs."
                : type == String.class ? "Must be a comma-separated list of non-empty values."
                : "Must be a comma-separated list of positive integers.";
    }

    private static Object toTypedArray(Class<?> type, List<Object> values) {
        if (type == Integer.class) return values.stream().mapToInt(v -> (Integer) v).toArray();
        if (type == Long.class) return values.stream().mapToLong(v -> (Long) v).toArray();
        if (type == UUID.class) return values.toArray(new UUID[0]);
        return values.toArray(new String[0]);
    }

    private static List<String> splitScope(String value) {
        return java.util.Arrays.stream(value.split(",")).map(String::trim).filter(x -> !x.isEmpty()).distinct().toList();
    }

    /**
     * Checks a claim against every declared scope and evidence format. Returns null when the model does not act on it.
     */
    public ClaimCheck validateClaim(String claimName, String value) {
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("Claim name is required.");
        Objects.requireNonNull(value, "value");
        var scopes = claimScopes.stream().filter(scope -> scope.claimName().equals(claimName)).toList();
        var evidence = allEvidence().filter(requirement -> requirement.claimName().equals(claimName)).toList();
        if (scopes.isEmpty() && evidence.isEmpty()) return null;
        Object typed = null;
        for (ClaimScopeDefinition scope : scopes) {
            Class<?> type = scopeMemberType(scope.entityType(), scope.member(), scope.claimName());
            List<String> items = splitScope(value);
            if (items.isEmpty() || items.size() > scope.maxValues())
                return ClaimCheck.invalid("Must contain between 1 and " + scope.maxValues() + " values.");
            List<Object> parsed = new ArrayList<>();
            for (String item : items) {
                Object one = parseScopeValue(type, item);
                if (one == null) return ClaimCheck.invalid(scopeFormat(type));
                parsed.add(one);
            }
            typed = toTypedArray(type, parsed);
        }
        for (CapabilityEvidence requirement : evidence) {
            String error = requirement.formatError(value);
            if (error != null) return ClaimCheck.invalid(error);
        }
        return new ClaimCheck(true, null, typed == null ? value : typed);
    }

    private static List<String> claimValues(AuthorizationIdentity identity, String name) {
        var values = new ArrayList<String>();
        if (identity == null) return values;
        identity.claims().forEach((key, value) -> { if (key.equalsIgnoreCase(name) && value != null) values.add(value); });
        identity.multiValuedClaims().forEach((key, set) -> { if (key.equalsIgnoreCase(name)) values.addAll(set); });
        return values;
    }

    private boolean isReadOnly(AuthorizationIdentity identity) {
        return identity != null && readOnlyClaims.stream().anyMatch(rule ->
                claimValues(identity, rule.claimName()).stream().anyMatch(v -> v.equalsIgnoreCase(rule.value())));
    }

    private AuthorizationPredicate narrow(AuthorizationPredicate predicate, AuthorizationIdentity identity, EntityId entityId,
            Map<String, java.util.Collection<String>> allowLists) {
        for (ClaimScopeDefinition scope : claimScopes) {
            String name = entities.get(scope.entityType());
            if (name == null || !EntityId.create(name).equals(entityId)) continue;
            List<String> claimedValues = claimValues(identity, scope.claimName());
            List<String> fromClaim = claimedValues.isEmpty() ? null : claimedValues.stream()
                    .flatMap(c -> java.util.Arrays.stream(c.split(","))).map(String::trim)
                    .filter(x -> !x.isEmpty()).distinct().toList();
            java.util.Collection<String> fromHost = allowLists == null ? null : allowLists.get(scope.claimName());
            Class<?> memberType = scopeMemberType(scope.entityType(), scope.member(), scope.claimName());
            if (fromClaim != null && (fromClaim.size() > scope.maxValues()
                    || fromClaim.stream().anyMatch(v -> parseScopeValue(memberType, v) == null))) {
                AuthorizationPredicate none = AuthorizationPredicate.constant("false");
                predicate = predicate == null ? none : AuthorizationPredicate.and(predicate, none);
                continue;
            }
            List<String> allowed = fromHost == null ? fromClaim
                    : fromClaim == null ? fromHost.stream().distinct().toList()
                    : fromHost.stream().filter(fromClaim::contains).distinct().toList();
            if (allowed == null) continue;
            AuthorizationPredicate rows = null;
            for (String value : allowed) {
                AuthorizationPredicate equals = AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), scope.member()),
                        AuthorizationPredicate.constant(value));
                rows = rows == null ? equals : AuthorizationPredicate.or(rows, equals);
            }
            if (rows == null) rows = AuthorizationPredicate.constant("false");
            predicate = predicate == null ? rows : AuthorizationPredicate.and(predicate, rows);
        }
        return predicate;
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

    /**
     * Creates a policy for an already-authenticated role and server-derived identity claims. Extra claims cannot
     * replace identity claims, the role, or claims bound to actor members.
     */
    public ISemanticAuthorizationPolicy createPolicy(String role, Map<String, String> identity, Map<String, String> claims,
            Map<String, ? extends java.util.Collection<String>> allowLists, boolean readOnly, java.time.Clock clock) {
        if (role == null || role.isBlank()) throw new IllegalArgumentException("Role is required.");
        Objects.requireNonNull(identity, "identity");
        var values = new LinkedHashMap<String, String>();
        var reserved = new java.util.HashSet<String>();
        identity.forEach((name, value) -> {
            if (value == null || value.isBlank()) throw new IllegalArgumentException("Identity claim '" + name + "' is required.");
            values.put(name, value);
            reserved.add(name.toLowerCase(java.util.Locale.ROOT));
        });
        reserved.add("role");
        this.claims.values().forEach(binding -> reserved.add(binding.claimName().toLowerCase(java.util.Locale.ROOT)));
        if (claims != null) claims.forEach((name, value) -> {
            if (!reserved.contains(name.toLowerCase(java.util.Locale.ROOT)) && value != null) values.put(name, value);
        });
        var principal = new AuthorizationIdentity(true, Set.of(role), values);
        return createPolicy(() -> principal, clock == null ? java.time.Clock.systemUTC() : clock, allowLists, readOnly);
    }

    public ISemanticAuthorizationPolicy createPolicy(Supplier<AuthorizationIdentity> identityAccessor) {
        return createPolicy(identityAccessor, java.time.Clock.systemUTC());
    }

    /** As {@link #createPolicy(Supplier)} with a clock for capability lifetimes. */
    public ISemanticAuthorizationPolicy createPolicy(Supplier<AuthorizationIdentity> identityAccessor, java.time.Clock clock) {
        return createPolicy(identityAccessor, clock, null, false);
    }

    /** Creates a policy with server-side allow-lists intersected with claim scopes and an optional read-only flag. */
    public ISemanticAuthorizationPolicy createPolicy(Supplier<AuthorizationIdentity> identityAccessor, java.time.Clock clock,
            Map<String, ? extends java.util.Collection<String>> allowLists, boolean readOnly) {
        Objects.requireNonNull(identityAccessor, "identityAccessor");
        Objects.requireNonNull(clock, "clock");
        var lists = new java.util.TreeMap<String, java.util.Collection<String>>(String.CASE_INSENSITIVE_ORDER);
        if (allowLists != null) allowLists.forEach((name, list) -> {
            if (claimScopes.stream().noneMatch(scope -> scope.claimName().equalsIgnoreCase(name)))
                throw new IllegalArgumentException("No claim scope named '" + name + "' is declared.");
            lists.put(name, list);
        });
        return buildPolicy(identityAccessor, clock, lists, readOnly);
    }

    private ISemanticAuthorizationPolicy buildPolicy(Supplier<AuthorizationIdentity> identityAccessor, java.time.Clock clock,
            Map<String, java.util.Collection<String>> lists, boolean readOnlyFlag) {
        return new IExplicitNamedOperationPolicy() {
            private boolean readOnly() { return readOnlyFlag || isReadOnly(identityAccessor.get()); }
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
            @Override public boolean canMutateEntity(EntityId id, com.foundgine.core.semantic.planning.mutation.MutationKind kind) {
                if (readOnly()) return false;
                java.util.function.Predicate<AuthorizationDeclarationIr.Operation> granted =
                        op -> rules(id).stream().anyMatch(r -> has(r, op));
                return switch (kind) {
                    case CREATE -> granted.test(AuthorizationDeclarationIr.Operation.CREATE);
                    case UPDATE -> granted.test(AuthorizationDeclarationIr.Operation.UPDATE);
                    case DELETE -> granted.test(AuthorizationDeclarationIr.Operation.DELETE);
                    // An upsert may do either, so it needs both.
                    case UPSERT -> granted.test(AuthorizationDeclarationIr.Operation.CREATE)
                            && granted.test(AuthorizationDeclarationIr.Operation.UPDATE);
                };
            }
            @Override public boolean canWriteEntity(EntityId id) { return !readOnly() && rules(id).stream().anyMatch(r -> has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE) || has(r, AuthorizationDeclarationIr.Operation.DELETE)); }
            @Override public boolean canAccessField(EntityId id, FieldId field) {
                var grants = rules(id).stream().filter(r -> has(r, AuthorizationDeclarationIr.Operation.READ)).toList();
                return !grants.isEmpty() && grants.stream().allMatch(r -> selectionAllows(id, field, r.fieldSelection())
                        && memberAllowed(id, field.value(), r.fields(), AuthorizationDeclarationIr.Operation.READ, false));
            }
            @Override public boolean canWriteField(EntityId id, FieldId field) {
                var grants = rules(id).stream().filter(r -> has(r, AuthorizationDeclarationIr.Operation.CREATE) || has(r, AuthorizationDeclarationIr.Operation.UPDATE)).toList();
                return !readOnly() && !grants.isEmpty() && grants.stream().allMatch(r -> selectionAllows(id, field, r.fieldSelection())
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
                return !readOnly() && !grants.isEmpty() && grants.stream().allMatch(r -> memberAllowed(id, relationship.value(), r.relationships(), AuthorizationDeclarationIr.Operation.CREATE, true) || memberAllowed(id, relationship.value(), r.relationships(), AuthorizationDeclarationIr.Operation.UPDATE, true));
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
                predicate = FoundgineAuthorizationModel.this.narrow(predicate, identity, id, lists);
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
                    var candidates = new ArrayList<String>();
                    String single = identity.claims().get(requirement.claimName());
                    if (single != null) candidates.add(single);
                    candidates.addAll(identity.multiValuedClaims().getOrDefault(requirement.claimName(), Set.<String>of()));
                    boolean present = candidates.stream().anyMatch(v ->
                            (requirement.value() == null || requirement.value().equals(v)) && requirement.formatError(v) == null);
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
                // One entity grant covers reads and writes, so its row rule and claim scopes restrict both.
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
                return FoundgineAuthorizationModel.this.narrow(combined, identity, id, lists);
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
        var compiled = new FoundgineAuthorizationModel(definition.claims, definition.roles, entities,
                List.of(), List.of(), entities.keySet());
        for (ClaimScopeDefinition scope : definition.claimScopes)
            compiled = compiled.withClaimScope(scope.entityType(), scope.claimName(), scope.member(), scope.maxValues());
        for (ReadOnlyDefinition rule : definition.readOnlyClaims)
            compiled = compiled.withReadOnlyWhen(rule.claimName(), rule.value());
        return compiled;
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
