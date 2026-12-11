package com.foundgine.runtime;

import com.foundgine.core.execution.CancellationToken;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Base class for business logic around an intent in a domain API. Hooks run only when a caller is present, and the
 * before method runs <b>before</b> the application boundary authorizes the intent.
 */
public class FoundgineIntentBoundaryHooks<TPrincipal> {
    /**
     * Complete with null to continue, or with a failure result to reject the intent. Failing also stops it.
     * A successful result is not allowed: a hook cannot stand in for execution.
     */
    public CompletionStage<FoundgineIntentResult> beforeIntent(
            FoundgineIntentScope<TPrincipal> scope, CancellationToken cancellationToken) {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Runs once the intent ends, including rejection, failure and cancellation. {@code result} is null when the
     * intent threw. It cannot change the outcome, because a mutation may already be committed.
     */
    public CompletionStage<Void> afterIntent(FoundgineIntentScope<TPrincipal> scope, FoundgineIntentResult result,
            CancellationToken cancellationToken) {
        return CompletableFuture.completedFuture(null);
    }

    /** Called when the after method fails. The default writes to the platform logger. */
    public void onAfterIntentError(FoundgineIntentScope<TPrincipal> scope, Throwable error) {
        System.getLogger(FoundgineIntentBoundaryHooks.class.getName()).log(System.Logger.Level.ERROR,
                "Foundgine after-intent hook failed (correlation " + scope.correlationId() + ")", error);
    }
}
