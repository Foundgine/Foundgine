package com.foundgine.extensions.temporal.activities;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookContext;

/**
 * Override to run business logic around a whole intent in the Temporal service. Both methods run inside an activity
 * (I/O is allowed) under a worker-minted security context. Delivery is at-least-once, so overrides MUST be idempotent.
 *
 * <p>{@link #beforeIntent} runs before the first step; throwing stops the intent. {@link #afterIntent} runs once the
 * intent ends, whatever the outcome. Throwing from it on a {@code Completed} intent compensates and fails the process;
 * on any other outcome the original cause is kept. Enable with {@code FoundgineTemporalOptions.intentHooks}.
 */
public class FoundgineIntentHooks {
    public void beforeIntent(FoundgineIntentHookContext context, CancellationToken token) throws Exception { }

    public void afterIntent(FoundgineIntentHookContext context, CancellationToken token) throws Exception { }
}
