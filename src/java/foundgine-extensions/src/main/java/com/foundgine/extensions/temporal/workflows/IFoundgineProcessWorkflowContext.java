package com.foundgine.extensions.temporal.workflows;

import com.foundgine.extensions.temporal.activities.FoundgineActivityFailureException;
import com.foundgine.extensions.temporal.contracts.FoundgineActivityPolicy;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.workflow.IntentDomainMetadata;
import java.util.List;
import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * The only way workflow code touches the outside world, so the same {@link FoundgineProcessWorkflow} runs on the
 * in-process reference engine or behind a Temporal SDK adapter (map these two calls to {@code ExecuteActivityAsync}
 * and {@code WaitConditionAsync}). Workflow code stays deterministic: no I/O, no clocks, no service calls.
 */
public interface IFoundgineProcessWorkflowContext {
    /**
     * Discovers host-configured domain metadata through an activity boundary. Implementations must record the
     * returned snapshot in workflow history; this method must never perform network I/O in replay-sensitive code.
     */
    List<IntentDomainMetadata.Document> discoverDomainMetadata(FoundgineActivityPolicy policy);

    /**
     * Executes the operation activity with the retry and timeout rules of the policy.
     *
     * @param cancellable when false the call ignores workflow cancellation (compensation must still run)
     * @throws FoundgineActivityFailureException once retries are exhausted or the failure is non-retryable
     * @throws FoundgineWorkflowCancelledException when {@code cancellable} and the workflow is cancelled
     */
    FoundgineOperationResult executeActivity(FoundgineOperationRequest request, FoundgineActivityPolicy policy,
            boolean cancellable);

    /**
     * Runs one intent hook through an activity boundary, with the same retry rules as operations.
     *
     * @param cancellable false for the hook that reports a failed, rejected or cancelled intent
     */
    default void executeIntentHook(FoundgineIntentHookRequest request, FoundgineActivityPolicy policy,
            boolean cancellable) {
        throw new FoundgineActivityFailureException("This workflow engine does not support intent hooks.", null,
                "IntentHooksNotSupported", true);
    }

    /**
     * Blocks until the condition holds or the timeout elapses.
     *
     * @param timeout null for no timeout
     * @return true when the condition held, false on timeout
     * @throws FoundgineWorkflowCancelledException when the workflow is cancelled while waiting
     */
    boolean waitCondition(BooleanSupplier condition, Duration timeout);

    /** False only when replaying history recorded before initiators were barred from approving their own steps. */
    default boolean enforceInitiatorSeparation() { return true; }
}
