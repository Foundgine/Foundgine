package com.foundgine.extensions.temporal.hosting;

import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessInput;

/**
 * The workflow-engine seam, shaped after the parts of {@code ITemporalClient} the integration uses. Adapt the
 * Temporal Java SDK to it in the host; {@link InProcessFoundgineWorkflowEngine} is a reference implementation for
 * samples and tests.
 */
public interface IFoundgineWorkflowClient {
    /**
     * Starts the process under a deterministic id. Running and successfully completed duplicates
     * are rejected; failed or cancelled executions may be restarted.
     *
     * Implementations must atomically reject an existing running or successfully completed id;
     * failed/cancelled executions may be restarted. This is the idempotency boundary for outbox
     * delivery and HTTP retries.
     *
     * @return true when a new execution was started, false when the id already existed
     */
    boolean start(String workflowId, FoundgineProcessInput input);

    /** @return null when no such workflow exists */
    FoundgineWorkflowDescription describe(String workflowId);

    /** Delivers the {@code decision} signal. @return false when no such workflow exists */
    boolean signalDecision(String workflowId, FoundgineApprovalDecision decision);

    /** Requests cancellation. @return false when no such workflow exists */
    boolean cancel(String workflowId);
}
