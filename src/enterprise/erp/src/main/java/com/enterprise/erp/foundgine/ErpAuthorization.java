package com.enterprise.erp.foundgine;

import com.enterprise.erp.security.ErpCaller;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.providers.storage.orm.jpa.FoundgineOrm;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import java.util.Map;
import java.util.Set;

/**
 * Binds the validated ERP JWT caller to Foundgine's semantic authorization pipeline. The rules themselves (role matrix,
 * tenant row filter, admin-only internal fields) are declared fluently in {@link ErpFoundgineModel}; this class only turns
 * the caller into a trusted {@link AuthorizationIdentity}. A caller without a tenant fails closed. Writes remain in the
 * ERP application services, which own their transactions.
 */
public final class ErpAuthorization implements FoundgineOrm.Authorization<ErpCaller> {
    private static final FoundgineAuthorizationModel MODEL =
            FoundgineAuthorization.buildAuthorization(new ErpFoundgineModel());

    @Override
    public ISemanticAuthorizationPolicy policy(ErpCaller caller, MetadataRegistry metadata) {
        AuthorizationIdentity identity = identity(caller);
        return MODEL.createPolicy(() -> identity);
    }

    @Override
    public ExecutionContext executionContext(ErpCaller caller) {
        return MODEL.createExecutionContext(identity(caller));
    }

    private static AuthorizationIdentity identity(ErpCaller caller) {
        String tenant = caller.requireTenant();
        return new AuthorizationIdentity(true, Set.copyOf(caller.roles()), Map.of(ErpCaller.TENANT_CLAIM, tenant));
    }
}
