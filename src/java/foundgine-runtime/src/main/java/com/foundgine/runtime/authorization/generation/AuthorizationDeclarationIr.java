package com.foundgine.runtime.authorization.generation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Language-neutral compiler input for generated authorization policies. Schema version 1 is the base shape; version 2
 * adds field selections on a grant; version 3 adds per-capability conditions (and includes version 2). The shapes match
 * the C# IR. A declaration that carries a feature newer than its schema version is rejected, never reinterpreted.
 */
public record AuthorizationDeclarationIr(
        int schemaVersion,
        String actorType,
        List<Claim> claims,
        List<Entity> entities,
        List<Role> roles,
        List<Overlay> overlays) {

    public static final int CURRENT_SCHEMA_VERSION = 1;
    /**
     * First schema version that may carry a {@link FieldSelection} on a grant. {@link #CURRENT_SCHEMA_VERSION} stays 1:
     * the Java processor emits version 2 only for a declaration that uses field selections, as it does for version 3.
     */
    public static final int FIELD_SELECTIONS_SCHEMA_VERSION = 2;
    /** First schema version that may carry {@link CapabilityCondition}s on a grant. */
    public static final int CAPABILITY_CONDITIONS_SCHEMA_VERSION = 3;

    public AuthorizationDeclarationIr {
        claims = List.copyOf(claims);
        entities = List.copyOf(entities);
        roles = List.copyOf(roles);
        overlays = List.copyOf(overlays);
    }

    /** Returns canonical declaration order for deterministic cross-language emission. */
    public AuthorizationDeclarationIr normalize() {
        var normalizedClaims = claims.stream().sorted(java.util.Comparator.comparing(Claim::member)).toList();
        var normalizedEntities = entities.stream().sorted(java.util.Comparator.comparing(Entity::semanticId)).toList();
        var normalizedRoles = roles.stream().sorted(java.util.Comparator.comparing(Role::name)).map(role ->
                new Role(role.name(), role.grants().stream().sorted(java.util.Comparator.comparing(Grant::entityId)).map(grant ->
                        new Grant(grant.entityId(), grant.operations().stream().distinct().sorted().toList(), grant.scope(), grant.predicate(),
                                grant.fields().stream().sorted(java.util.Comparator.comparing(MemberGrant::member)).map(this::normalizeMember).toList(),
                                grant.relationships().stream().sorted(java.util.Comparator.comparing(MemberGrant::member)).map(this::normalizeMember).toList(),
                                grant.capabilities().stream().distinct().sorted().toList(),
                                grant.capabilityConditions().stream().sorted(java.util.Comparator.comparing(CapabilityCondition::capability))
                                        .map(condition -> new CapabilityCondition(condition.capability(), condition.predicate(),
                                                condition.maxAgeSeconds(), condition.authTimeClaim(),
                                                condition.evidence().stream().distinct()
                                                        .sorted(java.util.Comparator.comparing(Evidence::claimName, java.util.Comparator.nullsFirst(String::compareTo))
                                                                .thenComparing(e -> e.value() == null ? "" : e.value())
                                                                .thenComparing(e -> e.pattern() == null ? "" : e.pattern()))
                                                        .toList()))
                                        .toList(),
                                grant.fieldSelection())).toList())).toList();
        // Overlay order is semantic: operations are applied sequentially and must not be reordered.
        return new AuthorizationDeclarationIr(schemaVersion, actorType, normalizedClaims, normalizedEntities, normalizedRoles, overlays);
    }

    /** Applies explicit role overlays in declaration order and returns a fully resolved declaration. */
    public AuthorizationDeclarationIr resolveOverlays() {
        var errors = new ArrayList<>(validate());
        if (!errors.isEmpty()) throw new IllegalStateException("Authorization overlay compilation failed: " + String.join("; ", errors));
        var roles = new java.util.LinkedHashMap<String, Role>();
        roles().forEach(role -> roles.put(role.name(), role));
        for (int index = 0; index < overlays.size(); index++) {
            Overlay overlay = overlays.get(index);
            Role target = roles.get(overlay.target());
            Role source = roles.get(overlay.source());
            if (target == null) { errors.add("Overlay #" + (index + 1) + " (" + overlay.operation() + ") targets unknown role '" + overlay.target() + "'."); continue; }
            if (source == null) { errors.add("Overlay #" + (index + 1) + " (" + overlay.operation() + ") references unknown source role '" + overlay.source() + "'."); continue; }
            if (overlay.target().equals(overlay.source())) { errors.add("Overlay #" + (index + 1) + " cannot use role '" + overlay.target() + "' as both target and source."); continue; }
            switch (overlay.operation()) {
                case ADD -> {
                    var grants = new java.util.TreeMap<String, Grant>();
                    target.grants().forEach(g -> grants.put(g.entityId(), g));
                    boolean conflict = false;
                    for (Grant grant : source.grants()) if (grants.putIfAbsent(grant.entityId(), grant) != null) {
                        errors.add("Overlay #" + (index + 1) + " add conflict for role '" + overlay.target() + "', entity '" + grant.entityId() + "' (source role '" + overlay.source() + "').");
                        conflict = true;
                    }
                    if (!conflict) roles.put(overlay.target(), new Role(target.name(), List.copyOf(grants.values())));
                }
                case OVERRIDE -> roles.put(overlay.target(), new Role(target.name(), source.grants()));
                case NARROW -> {
                    var constraints = new java.util.HashMap<String, Grant>();
                    source.grants().forEach(g -> constraints.put(g.entityId(), g));
                    var narrowed = target.grants().stream().filter(g -> constraints.containsKey(g.entityId()))
                            .map(g -> intersect(g, constraints.get(g.entityId()))).filter(g -> !g.operations().isEmpty())
                            .sorted(java.util.Comparator.comparing(Grant::entityId)).toList();
                    roles.put(overlay.target(), new Role(target.name(), narrowed));
                }
            }
        }
        if (!errors.isEmpty()) throw new IllegalStateException("Authorization overlay compilation failed: " + String.join("; ", errors));
        var resolved = new AuthorizationDeclarationIr(schemaVersion, actorType, claims, entities,
                roles.values().stream().sorted(java.util.Comparator.comparing(Role::name)).toList(), List.of());
        var resolvedErrors = resolved.validate();
        if (!resolvedErrors.isEmpty()) throw new IllegalStateException("Resolved authorization declaration is invalid: " + String.join("; ", resolvedErrors));
        return resolved;
    }

    private static Grant intersect(Grant left, Grant right) {
        var operations = left.operations().stream().filter(right.operations()::contains).distinct().sorted().toList();
        Scope scope = left.scope() == Scope.NESTED || right.scope() == Scope.NESTED ? Scope.NESTED
                : left.scope() == Scope.ROOT && right.scope() == Scope.ROOT ? Scope.ROOT : Scope.NONE;
        Predicate predicate = left.predicate() == null ? right.predicate() : right.predicate() == null ? left.predicate()
                : new And(left.predicate(), right.predicate());
        var fields = intersectMembers(left.fields(), right.fields());
        var relationships = intersectMembers(left.relationships(), right.relationships());
        // Empty member lists mean unrestricted for compatibility. If two explicit restrictions
        // have no common member, fail closed by removing this entity grant during narrowing.
        if (( !left.fields().isEmpty() && !right.fields().isEmpty() && fields.isEmpty()) ||
                (!left.relationships().isEmpty() && !right.relationships().isEmpty() && relationships.isEmpty())) operations = List.of();
        var capabilities = new ArrayList<>(left.capabilities().stream().filter(right.capabilities()::contains).distinct().sorted().toList());
        // A narrowed capability must satisfy both sides: predicates AND, the shorter lifetime, all evidence.
        // Two lifetimes measured from different claims cannot be combined, so that capability is dropped (fail closed).
        var conditions = new ArrayList<CapabilityCondition>();
        for (String name : List.copyOf(capabilities)) {
            CapabilityCondition a = left.capabilityConditions().stream().filter(x -> x.capability().equals(name)).findFirst().orElse(null);
            CapabilityCondition b = right.capabilityConditions().stream().filter(x -> x.capability().equals(name)).findFirst().orElse(null);
            if (a == null || b == null) {
                CapabilityCondition only = a != null ? a : b;
                if (only != null) conditions.add(only);
                continue;
            }
            if (a.maxAgeSeconds() != null && b.maxAgeSeconds() != null && !java.util.Objects.equals(a.authTimeClaim(), b.authTimeClaim())) {
                capabilities.remove(name);
                continue;
            }
            CapabilityCondition lifetime = a.maxAgeSeconds() == null ? b : b.maxAgeSeconds() == null ? a
                    : a.maxAgeSeconds() <= b.maxAgeSeconds() ? a : b;
            conditions.add(new CapabilityCondition(name,
                    a.predicate() == null ? b.predicate() : b.predicate() == null ? a.predicate() : new And(a.predicate(), b.predicate()),
                    lifetime.maxAgeSeconds(), lifetime.authTimeClaim(),
                    java.util.stream.Stream.concat(a.evidence().stream(), b.evidence().stream()).distinct().toList()));
        }
        // Narrowing may only remove access: a field must be allowed by both selections.
        FieldSelection selection = left.fieldSelection() == null ? right.fieldSelection()
                : right.fieldSelection() == null ? left.fieldSelection()
                : left.fieldSelection().intersect(right.fieldSelection());
        return new Grant(left.entityId(), operations, scope, predicate, fields, relationships, List.copyOf(capabilities), List.copyOf(conditions), selection);
    }

    private static List<MemberGrant> intersectMembers(List<MemberGrant> left, List<MemberGrant> right) {
        if (left.isEmpty()) return right;
        if (right.isEmpty()) return left;
        var rightByName = new java.util.HashMap<String, MemberGrant>();
        right.forEach(x -> rightByName.put(x.member(), x));
        return left.stream().filter(x -> rightByName.containsKey(x.member())).map(x -> new MemberGrant(x.member(),
                x.operations().stream().filter(rightByName.get(x.member()).operations()::contains).distinct().sorted().toList()))
                .filter(x -> !x.operations().isEmpty()).sorted(java.util.Comparator.comparing(MemberGrant::member)).toList();
    }

    private MemberGrant normalizeMember(MemberGrant member) {
        return new MemberGrant(member.member(), member.operations().stream().distinct().sorted().toList());
    }

    /** Validates structural invariants before a generator is allowed to emit source. */
    public List<String> validate() {
        var errors = new ArrayList<String>();
        if (schemaVersion < CURRENT_SCHEMA_VERSION || schemaVersion > CAPABILITY_CONDITIONS_SCHEMA_VERSION) errors.add("Unsupported authorization IR schema version '" + schemaVersion + "'.");
        if (actorType == null || actorType.isBlank()) errors.add("Authorization actor type is required.");
        unique(claims.stream().map(Claim::member).toList(), "claim actor member", errors);
        unique(entities.stream().map(Entity::semanticId).toList(), "semantic entity ID", errors);
        unique(roles.stream().map(Role::name).toList(), "role", errors);
        Set<String> entityIds = new HashSet<>(entities.stream().map(Entity::semanticId).toList());
        for (Role role : roles) {
            if (role.name() == null || role.name().isBlank()) errors.add("Role name is required.");
            unique(role.grants().stream().map(Grant::entityId).toList(), "entity grant in role '" + role.name() + "'", errors);
            for (Grant grant : role.grants()) {
                if (!entityIds.contains(grant.entityId())) errors.add("Role '" + role.name() + "' references unknown entity '" + grant.entityId() + "'.");
                if (grant.scope() == Scope.ROOT && !grant.operations().contains(Operation.READ))
                    errors.add("Role '" + role.name() + "' declares root scope for '" + grant.entityId() + "' without read permission.");
                if (schemaVersion < FIELD_SELECTIONS_SCHEMA_VERSION && grant.fieldSelection() != null)
                    errors.add("Role '" + role.name() + "' / '" + grant.entityId() + "': field selections require authorization IR schema version " + FIELD_SELECTIONS_SCHEMA_VERSION + ".");
                if (grant.fieldSelection() != null && grant.fieldSelection().except().stream().anyMatch(String::isBlank))
                    errors.add("Role '" + role.name() + "' / '" + grant.entityId() + "': field selection names a blank member.");
                if (schemaVersion < CAPABILITY_CONDITIONS_SCHEMA_VERSION && !grant.capabilityConditions().isEmpty())
                    errors.add("Role '" + role.name() + "' / '" + grant.entityId() + "': capability conditions require authorization IR schema version " + CAPABILITY_CONDITIONS_SCHEMA_VERSION + ".");
                unique(grant.capabilityConditions().stream().map(CapabilityCondition::capability).toList(),
                        "capability condition in role '" + role.name() + "' / '" + grant.entityId() + "'", errors);
                for (CapabilityCondition condition : grant.capabilityConditions()) {
                    String where = "Role '" + role.name() + "' / '" + grant.entityId() + "': capability '" + condition.capability() + "' ";
                    if (!grant.capabilities().contains(condition.capability()))
                        errors.add("Role '" + role.name() + "' / '" + grant.entityId() + "': conditions for undeclared capability '" + condition.capability() + "'.");
                    if (condition.maxAgeSeconds() != null && condition.maxAgeSeconds() <= 0) errors.add(where + "lifetime must be positive.");
                    if (condition.maxAgeSeconds() != null && (condition.authTimeClaim() == null || condition.authTimeClaim().isBlank()))
                        errors.add(where + "lifetime needs an authentication time claim.");
                    if (condition.evidence().stream().anyMatch(e -> e.claimName() == null || e.claimName().isBlank()))
                        errors.add(where + "has evidence without a claim name.");
                    for (Evidence e : condition.evidence()) {
                        if (e.pattern() != null) {
                            try { java.util.regex.Pattern.compile(e.pattern()); }
                            catch (java.util.regex.PatternSyntaxException invalid) {
                                errors.add(where + "evidence '" + e.claimName() + "' has an invalid pattern: " + invalid.getDescription() + ".");
                            }
                        }
                        if (e.minLength() != null && e.minLength() < 0)
                            errors.add(where + "evidence '" + e.claimName() + "' minLength must not be negative.");
                        if (e.maxLength() != null && e.maxLength() < 0)
                            errors.add(where + "evidence '" + e.claimName() + "' maxLength must not be negative.");
                        if (e.minLength() != null && e.maxLength() != null && e.maxLength() < e.minLength())
                            errors.add(where + "evidence '" + e.claimName() + "' maxLength is below minLength.");
                    }
                }
                unique(grant.fields().stream().map(MemberGrant::member).toList(), "field grant in role '" + role.name() + "' / '" + grant.entityId() + "'", errors);
                unique(grant.relationships().stream().map(MemberGrant::member).toList(), "relationship grant in role '" + role.name() + "' / '" + grant.entityId() + "'", errors);
            }
        }
        for (Overlay overlay : overlays)
            if (overlay.target() == null || overlay.target().isBlank() || overlay.source() == null || overlay.source().isBlank())
                errors.add("Overlay target and source are required.");
        return List.copyOf(errors);
    }

    private static void unique(List<String> values, String description, List<String> errors) {
        Set<String> seen = new HashSet<>();
        for (String value : values)
            if (value != null && !value.isBlank() && !seen.add(value)) errors.add("Duplicate " + description + " '" + value + "'.");
    }

    public record Claim(String member, String claimName, ScalarType scalarType) {}
    public record Entity(String semanticId, String sourceType) {}
    public record Role(String name, List<Grant> grants) { public Role { grants = List.copyOf(grants); } }
    public record Grant(String entityId, List<Operation> operations, Scope scope, Predicate predicate,
                        List<MemberGrant> fields, List<MemberGrant> relationships, List<String> capabilities,
                        List<CapabilityCondition> capabilityConditions, FieldSelection fieldSelection) {
        public Grant {
            operations = List.copyOf(operations); fields = List.copyOf(fields);
            relationships = List.copyOf(relationships); capabilities = List.copyOf(capabilities);
            capabilityConditions = capabilityConditions == null ? List.of() : List.copyOf(capabilityConditions);
        }
        /** A grant without a field selection. */
        public Grant(String entityId, List<Operation> operations, Scope scope, Predicate predicate,
                     List<MemberGrant> fields, List<MemberGrant> relationships, List<String> capabilities,
                     List<CapabilityCondition> capabilityConditions) {
            this(entityId, operations, scope, predicate, fields, relationships, capabilities, capabilityConditions, null);
        }
        /** A grant without capability conditions or a field selection. */
        public Grant(String entityId, List<Operation> operations, Scope scope, Predicate predicate,
                     List<MemberGrant> fields, List<MemberGrant> relationships, List<String> capabilities) {
            this(entityId, operations, scope, predicate, fields, relationships, capabilities, List.of(), null);
        }
    }
    public enum FieldMode { INCLUDE_ALL, EXCLUDE_ALL }
    /**
     * Field selection (schema version 2): a starting mode and the members that are exceptions to it. {@code INCLUDE_ALL}
     * allows every field except the listed ones; {@code EXCLUDE_ALL} allows only the listed ones. It restricts both
     * reading and writing of scalar fields and never grants an operation by itself.
     */
    public record FieldSelection(FieldMode mode, List<String> except) {
        public static final FieldSelection ALL = new FieldSelection(FieldMode.INCLUDE_ALL, List.of());
        public static final FieldSelection NONE = new FieldSelection(FieldMode.EXCLUDE_ALL, List.of());
        public FieldSelection {
            java.util.Objects.requireNonNull(mode, "mode");
            java.util.Objects.requireNonNull(except, "except");
            except = except.stream().distinct().sorted().toList();
        }
        public boolean allows(String member) { return (mode == FieldMode.INCLUDE_ALL) != except.contains(member); }
        /**
         * Allows the members again after {@code EXCLUDE_ALL} (builds an allow-list), or removes earlier exclusions.
         * Rejected when every field is already included, because it would not restrict anything.
         */
        public FieldSelection include(String... members) {
            if (mode == FieldMode.INCLUDE_ALL && except.isEmpty())
                throw new IllegalStateException("include(" + String.join(", ", members) + ") has no effect because every field is already included. Call excludeAll() first to build an allow-list.");
            return mode == FieldMode.INCLUDE_ALL ? remove(members) : add(members);
        }
        public FieldSelection exclude(String... members) { return mode == FieldMode.INCLUDE_ALL ? add(members) : remove(members); }
        /** The selection that allows only what both selections allow. */
        public FieldSelection intersect(FieldSelection other) {
            if (mode == FieldMode.INCLUDE_ALL)
                return other.mode == FieldMode.INCLUDE_ALL ? add(other.except.toArray(String[]::new)) : other.intersect(this);
            return new FieldSelection(mode, except.stream().filter(other::allows).toList());
        }
        private FieldSelection add(String... members) {
            var all = new ArrayList<>(except); all.addAll(List.of(members));
            return new FieldSelection(mode, all);
        }
        private FieldSelection remove(String... members) {
            var all = new ArrayList<>(except); all.removeAll(List.of(members));
            return new FieldSelection(mode, all);
        }
    }
    /** Conditions of one named capability (schema version 3). Lifetime is seconds since the authentication-time claim. */
    public record CapabilityCondition(String capability, Predicate predicate, Long maxAgeSeconds, String authTimeClaim,
                                      List<Evidence> evidence) {
        public CapabilityCondition { evidence = evidence == null ? List.of() : List.copyOf(evidence); }
    }
    /**
     * A claim the authenticated identity must carry, optionally with a specific value and a format:
     * a regular expression searched in the value and an inclusive length range. A null component adds no constraint.
     */
    public record Evidence(String claimName, String value, String pattern, Integer minLength, Integer maxLength) {
        public Evidence(String claimName, String value) { this(claimName, value, null, null, null); }
    }
    public record MemberGrant(String member, List<Operation> operations) { public MemberGrant { operations = List.copyOf(operations); } }
    public record Overlay(OverlayOperation operation, String target, String source) {}

    public sealed interface Predicate permits Constant, Actor, Resource, Equal, NotEqual, And, Or, Not {}
    public record Constant(boolean value) implements Predicate {}
    public record Actor(String name) implements Predicate {}
    public record Resource(String name) implements Predicate {}
    public record Equal(Predicate left, Predicate right) implements Predicate {}
    public record NotEqual(Predicate left, Predicate right) implements Predicate {}
    public record And(Predicate left, Predicate right) implements Predicate {}
    public record Or(Predicate left, Predicate right) implements Predicate {}
    public record Not(Predicate operand) implements Predicate {}

    public enum ScalarType { STRING, INT32, INT64, UUID }
    public enum Operation { READ, CREATE, UPDATE, DELETE }
    public enum Scope { NONE, ROOT, NESTED }
    public enum OverlayOperation { ADD, OVERRIDE, NARROW }
}
