package com.enterprise.erp.integration;

import com.enterprise.erp.security.TenantRequiredException;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationException;
import io.temporal.failure.ApplicationFailure;
import org.springframework.stereotype.Component;

/**
 * Read-only. Failure mapping: a denied or tenant-less read is deterministic (Unauthorized); a fragment outside the
 * grammar, or one Foundgine cannot plan (unknown entity or field, a field the role may not see) is IntentRejected. Both are
 * non-retryable. Database or connection errors are left to propagate, so Temporal retries them.
 */
@Component
public class ErpOpenIntentActivitiesImpl implements OpenIntentActivities {
    public static final String UNAUTHORIZED = "Unauthorized";
    public static final String INTENT_REJECTED = "IntentRejected";

    private final ErpIntentReader reader;

    public ErpOpenIntentActivitiesImpl(ErpIntentReader reader) { this.reader = reader; }

    @Override
    public FragmentResult read(FragmentRequest request) {
        try {
            return OpenIntentActivities.rows(reader.read(request.tenantId(), request.intent()));
        } catch (SemanticAuthorizationException | TenantRequiredException e) {
            throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), UNAUTHORIZED);
        } catch (ErpIntentSpec.IntentRejectedException | IllegalArgumentException | IllegalStateException e) {
            throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), INTENT_REJECTED);
        }
    }
}
