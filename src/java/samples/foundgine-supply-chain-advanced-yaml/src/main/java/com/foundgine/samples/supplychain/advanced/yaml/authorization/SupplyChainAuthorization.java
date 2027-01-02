package com.foundgine.samples.supplychain.advanced.yaml.authorization;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import com.foundgine.samples.supplychain.advanced.yaml.model.SupplyChainFoundgineModel;
import com.foundgine.runtime.authorization.ClientClaimsValidator;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.claims.SupplyChainClaimConfiguration;
import com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel;

import java.util.*;

/**
 * Runtime adapter for the YAML-generated authorization declaration registered by {@link SupplyChainFoundgineModel}.
 * The only policy logic retained here is request-specific narrowing for validated warehouse allow-lists
 * and read-only callers; role, entity, field, relationship and named-capability grants live in the model.
 */
public final class SupplyChainAuthorization {
    private static final String TENANT_CLAIM = "tenant_id";
    private static final FoundgineAuthorizationModel DECLARED_MODEL =
            FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());
    private static final ClientClaimsValidator.Schema CLIENT_CLAIMS_SCHEMA = SupplyChainClaimConfiguration.build(DECLARED_MODEL);

    /** Claim schema compiled from the same fluent declarations used to generate authorization. */
    public static ClientClaimsValidator.Schema clientClaimsSchema() { return CLIENT_CLAIMS_SCHEMA; }
    private static final FoundgineAuthorizationModel COMMAND_MODEL =
            FoundgineAuthorization.buildAuthorization(new CommandAuthorizationModel());

    public enum Role {
        CUSTOMER,
        ANALYST,
        WAREHOUSE_OPERATOR,
        SUPPLY_CHAIN_MANAGER
    }

    public static ISemanticAuthorizationPolicy create(String tenantId, Role role) {
        return create(tenantId, role, Map.of());
    }

    public static ISemanticAuthorizationPolicy create(
            String tenantId, Role role, Map<String, String> validatedClaims) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(role, "role");
        if (tenantId.isBlank()) throw new IllegalArgumentException("tenantId is required.");
        Map<String, String> claims = normalizeClaims(validatedClaims);
        claims.put(TENANT_CLAIM, tenantId); // trusted host identity always wins over supplied claim data
        Set<Integer> warehouseScope = parseWarehouseScope(claims.get("warehouse"));
        boolean hasWarehouseScope = claims.containsKey("warehouse");
        boolean readOnly = "read-only".equalsIgnoreCase(claims.get("scope"));
        return createPolicy(role, claims, hasWarehouseScope ? warehouseScope : null, readOnly);
    }

    /**
     * Creates a policy from a host-created caller context. A non-null warehouse set is an allow-list;
     * an empty set intentionally denies all warehouse-scoped rows. Caller claims must already be validated.
     */
    public static ISemanticAuthorizationPolicy create(
            Authorization.Context caller, Map<String, String> validatedClaims) {
        Objects.requireNonNull(caller, "caller");
        Map<String, String> claims = normalizeClaims(validatedClaims);
        claims.put(TENANT_CLAIM, caller.tenantId());
        Set<Integer> scope = new LinkedHashSet<>(caller.allowedWarehouses());
        if (claims.containsKey("warehouse")) scope.retainAll(parseWarehouseScope(claims.get("warehouse")));
        // InventoryLot's warehouse restriction is already compiled from the fluent claimScope declaration.
        // Project the trusted host allow-list into that claim rather than applying a second predicate in the adapter.
        claims.put("warehouse", scope.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        boolean readOnly = caller.readOnly() || "read-only".equalsIgnoreCase(claims.get("scope"));
        return createPolicy(Role.valueOf(caller.role().name()), claims, scope, readOnly);
    }

    /** Same caller scope as {@link #create(Authorization.Context, Map)}, with all writes denied for the JPA read path. */
    public static ISemanticAuthorizationPolicy createReadOnly(
            Authorization.Context caller, Map<String, String> validatedClaims) {
        Objects.requireNonNull(caller, "caller");
        Map<String, String> claims = normalizeClaims(validatedClaims);
        claims.put(TENANT_CLAIM, caller.tenantId());
        Set<Integer> scope = new LinkedHashSet<>(caller.allowedWarehouses());
        if (claims.containsKey("warehouse")) scope.retainAll(parseWarehouseScope(claims.get("warehouse")));
        claims.put("warehouse", scope.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        return createPolicy(Role.valueOf(caller.role().name()), claims, scope, true);
    }

    public static ISemanticAuthorizationPolicy createReadPolicy(String tenantId, Role role) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(role, "role");
        if (tenantId.isBlank()) throw new IllegalArgumentException("tenantId is required.");
        return createPolicy(role, Map.of(TENANT_CLAIM, tenantId), null, true);
    }

    private static ISemanticAuthorizationPolicy createPolicy(
            Role role, Map<String, String> claims, Set<Integer> warehouseScope, boolean readOnly) {
        AuthorizationIdentity identity = new AuthorizationIdentity(true, Set.of(role.name()), Map.copyOf(claims));
        ISemanticAuthorizationPolicy declared = DECLARED_MODEL.createPolicy(() -> identity);
        ISemanticAuthorizationPolicy commands = COMMAND_MODEL.createPolicy(() -> identity);
        return new PolicyAdapter(declared, commands, warehouseScope, readOnly);
    }

    private static Map<String, String> normalizeClaims(Map<String, String> source) {
        Map<String, String> normalized = new LinkedHashMap<>();
        if (source != null) source.forEach((key, value) -> normalized.put(key.toLowerCase(Locale.ROOT), value));
        return normalized;
    }

    private static Set<Integer> parseWarehouseScope(String value) {
        if (value == null) return Set.of();
        Set<Integer> result = new LinkedHashSet<>();
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (trimmed.isEmpty()) continue;
            try {
                result.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Validated warehouse claim must contain integer IDs.", ex);
            }
        }
        return Set.copyOf(result);
    }

    public static FieldId field(String entity, String field) {
        return SupplyChainSemanticModel.field(entity, field);
    }

    public static RelationshipId relationship(String entity, String relationship) {
        return SupplyChainSemanticModel.relationship(entity, relationship);
    }

    private static final class PolicyAdapter implements ISemanticAuthorizationPolicy {
        private final ISemanticAuthorizationPolicy inner;
        private final ISemanticAuthorizationPolicy commands;
        private final Set<Integer> warehouseScope;
        private final boolean readOnly;

        private PolicyAdapter(
                ISemanticAuthorizationPolicy inner, ISemanticAuthorizationPolicy commands,
                Set<Integer> warehouseScope, boolean readOnly) {
            this.inner = Objects.requireNonNull(inner);
            this.commands = Objects.requireNonNull(commands);
            this.warehouseScope = warehouseScope == null ? null : Set.copyOf(warehouseScope);
            this.readOnly = readOnly;
        }

        @Override public boolean canAccessEntity(EntityId id) {
            return isCommand(id) ? commands.canAccessEntity(id) : inner.canAccessEntity(id);
        }
        @Override public boolean canAccessField(EntityId entity, FieldId field) {
            return isCommand(entity) ? commands.canAccessField(entity, field) : inner.canAccessField(entity, field);
        }
        @Override public boolean canAccessRelationship(EntityId entity, RelationshipId relationship) {
            return inner.canAccessRelationship(entity, relationship);
        }
        @Override public boolean canWriteEntity(EntityId id) {
            if (readOnly) return false;
            return isCommand(id) ? commands.canWriteEntity(id) : inner.canWriteEntity(id);
        }
        @Override public boolean canMutateEntity(EntityId id, com.foundgine.core.semantic.planning.mutation.MutationKind kind) {
            if (readOnly) return false;
            return isCommand(id) ? commands.canMutateEntity(id, kind) : inner.canMutateEntity(id, kind);
        }
        @Override public boolean canWriteField(EntityId entity, FieldId field) {
            if (readOnly) return false;
            return isCommand(entity) ? commands.canWriteField(entity, field) : inner.canWriteField(entity, field);
        }
        @Override public boolean canWriteRelationship(EntityId entity, RelationshipId relationship) {
            return !readOnly && inner.canWriteRelationship(entity, relationship);
        }

        @Override
        public AuthorizationPredicate getPredicate(EntityId id, AuthorizationOperation operation) {
            AuthorizationPredicate base = inner.getPredicate(id, operation);
            if (operation != AuthorizationOperation.READ || warehouseScope == null ||
                    !id.equals(SupplyChainSemanticModel.WAREHOUSE))
                return base;
            if (warehouseScope.isEmpty()) {
                AuthorizationPredicate deny = AuthorizationPredicate.constant("false");
                return base == null ? deny : AuthorizationPredicate.and(base, deny);
            }
            String member = id.equals(SupplyChainSemanticModel.WAREHOUSE) ? "Id" : "WarehouseId";
            AuthorizationPredicate scope = null;
            for (Integer warehouseId : warehouseScope) {
                AuthorizationPredicate equals = AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), member),
                        AuthorizationPredicate.constant(warehouseId.toString()));
                scope = scope == null ? equals : AuthorizationPredicate.or(scope, equals);
            }
            return base == null ? scope : AuthorizationPredicate.and(base, scope);
        }

        @Override
        public AuthorizationDecision getEntityAccess(EntityId id, AuthorizationOperation operation) {
            if (operation == AuthorizationOperation.WRITE && readOnly) return AuthorizationDecision.DENIED;
            return isCommand(id) ? commands.getEntityAccess(id, operation) : inner.getEntityAccess(id, operation);
        }

        @Override
        public AuthorizationDecision getEntityAccess(
                EntityId id, AuthorizationOperation operation, AuthorizationOperationName name) {
            if (operation == AuthorizationOperation.WRITE && readOnly) return AuthorizationDecision.DENIED;
            return isCommand(id) ? commands.getEntityAccess(id, operation, name) : inner.getEntityAccess(id, operation, name);
        }

        private static boolean isCommand(EntityId id) {
            return id.equals(EntityId.create("PlaceOrderCommand")) || id.equals(EntityId.create("CancelOrderCommand"));
        }
    }

    private SupplyChainAuthorization() {}
}
