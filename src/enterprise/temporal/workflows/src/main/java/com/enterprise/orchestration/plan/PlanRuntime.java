package com.enterprise.orchestration.plan;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The only way a plan touches the outside world. The interpreter is pure; every effect and every source of time goes
 * through this port, so one plan runs on Temporal and on a deterministic simulator. Implementations must be deterministic
 * on replay. Values passed in are owned by the callee; it must not mutate the workflow input it receives.
 */
public interface PlanRuntime {
    /** Null fields mean "engine default"; {@code maximumAttempts} 0 means unlimited. */
    record RetryPolicy(Long initialIntervalMs, Double backoffCoefficient, Long maximumIntervalMs, int maximumAttempts, List<String> doNotRetry) {}

    record ActivityCall(String name, String taskQueue, Object input, long timeoutMs, RetryPolicy retry, boolean detached) {}

    record ChildCall(String workflow, String taskQueue, String workflowId, Object input, String parentClosePolicy,
                     String idReusePolicy, Long timeoutMs) {}

    /** Runs the activity to completion. {@code detached}: it must complete even when the workflow is cancelled. Throws {@link PlanFailure}. */
    Object executeActivity(ActivityCall call);

    /** Runs a child workflow to completion. Throws {@link PlanFailure}. */
    Object executeChild(ChildCall call);

    /** Blocks until the condition holds (true) or the timeout elapses (false); a negative timeout means no timeout, so it only returns true. The condition is re-evaluated after every signal. */
    boolean await(long timeoutMs, BooleanSupplier condition);

    /** Runs the branches concurrently and returns when all finished; rethrows the first failure. */
    void parallel(List<Runnable> branches);
}
