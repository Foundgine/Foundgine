package com.foundgine.samples.supplychain.advanced.yaml.jpa;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.SupplyChainAuthorization;
import com.foundgine.samples.supplychain.advanced.yaml.model.SupplyChainFoundgineModel;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Runtime adapter for the advanced sample's canonical fluent authorization declaration on the JPA path. */
public final class AdvancedJpaPolicy {
    private static final String TENANT_CLAIM = "tenant_id";
    private static final FoundgineAuthorizationModel AUTHORIZATION =
            FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());

    private AdvancedJpaPolicy() {}

    /**
     * Compiles the same fluent declaration used by semantic intent and mutation execution. The JPA
     * demonstration is read-only, so the host context's read-only flag is preserved as deny-only narrowing.
     */
    public static ISemanticAuthorizationPolicy create(
            MetadataRegistry metadata, Authorization.Context caller) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(caller, "caller");
        requireEntity(metadata, "Warehouse");
        requireEntity(metadata, "InventoryLot");
        requireEntity(metadata, "Product");
        return SupplyChainAuthorization.createReadOnly(caller, Map.of());
    }

    /** Read-only policy for the canonical semantic intent pipeline, compiled from the YAML contract composed with the same fluent host model. */
    public static ISemanticAuthorizationPolicy createReadPolicy(
            String tenantId, SupplyChainAuthorization.Role role) {
        return SupplyChainAuthorization.createReadPolicy(tenantId, role);
    }

    /** Actor claims are projected only from the trusted host-created caller context. */
    public static ExecutionContext executionContext(Authorization.Context caller) {
        Objects.requireNonNull(caller, "caller");
        return AUTHORIZATION.createExecutionContext(identity(caller));
    }

    private static AuthorizationIdentity identity(Authorization.Context caller) {
        return new AuthorizationIdentity(
                true, Set.of(caller.role().name()), Map.of(TENANT_CLAIM, caller.tenantId()));
    }

    private static void requireEntity(MetadataRegistry metadata, String name) {
        for (var entity : metadata.entities()) if (entity.name().equals(name)) return;
        throw new IllegalStateException("Entity '" + name + "' is not in the JPA metadata.");
    }
}
