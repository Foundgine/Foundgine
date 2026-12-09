package com.enterprise.orchestration.plan.temporal;

import com.enterprise.orchestration.plan.PlanFailure;
import com.enterprise.orchestration.plan.PlanRuntime;
import io.temporal.activity.ActivityOptions;
import io.temporal.api.enums.v1.ParentClosePolicy;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.failure.ChildWorkflowFailure;
import io.temporal.failure.TemporalFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Promise;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The Temporal binding of {@link PlanRuntime}: every effect of a native plan goes through the SDK, so Temporal supplies the
 * determinism, retries, timers and history. Must run on a workflow thread (it calls {@code Workflow.*}).
 *
 * <p>Payloads are untyped: a plan passes and receives JSON-shaped values (maps, lists, strings, numbers), which the default
 * Jackson data converter produces and consumes, so the wire format is the cross-language JSON contract and a C# or Java
 * counterpart sees the same bytes. Numbers arrive as Integer/Long/Double; the interpreter normalises them.
 */
public final class TemporalPlanRuntime implements PlanRuntime {
    private static final int MAX_REASON = 500;

    @Override
    public Object executeActivity(ActivityCall call) {
        var options = ActivityOptions.newBuilder()
                .setTaskQueue(call.taskQueue())
                .setStartToCloseTimeout(Duration.ofMillis(call.timeoutMs()));
        if (call.retry() != null) options.setRetryOptions(retryOptions(call.retry()));
        var stub = Workflow.newUntypedActivityStub(options.build());
        try {
            if (!call.detached()) return stub.execute(call.name(), Object.class, call.input());
            // Detached: completes even when the workflow is cancelled (compensation and failure reporting).
            var result = new Object[1];
            Workflow.newDetachedCancellationScope(() -> result[0] = stub.execute(call.name(), Object.class, call.input())).run();
            return result[0];
        } catch (ActivityFailure e) {
            throw new PlanFailure(PlanFailure.Kind.ACTIVITY, typeOf(e), reasonOf(e));
        }
    }

    @Override
    public Object executeChild(ChildCall call) {
        var options = ChildWorkflowOptions.newBuilder()
                .setTaskQueue(call.taskQueue())
                .setParentClosePolicy(parentClose(call.parentClosePolicy()))
                .setWorkflowIdReusePolicy(idReuse(call.idReusePolicy()));
        if (call.workflowId() != null) options.setWorkflowId(call.workflowId());
        if (call.timeoutMs() != null) options.setWorkflowRunTimeout(Duration.ofMillis(call.timeoutMs()));
        var stub = Workflow.newUntypedChildWorkflowStub(call.workflow(), options.build());
        try {
            return stub.execute(Object.class, call.input());
        } catch (ChildWorkflowFailure e) {
            throw new PlanFailure(PlanFailure.Kind.CHILD, typeOf(e), reasonOf(e));
        }
    }

    @Override
    public boolean await(long timeoutMs, BooleanSupplier condition) {
        if (timeoutMs < 0) { // no timeout: only ever returns true
            Workflow.await(condition::getAsBoolean);
            return true;
        }
        return Workflow.await(Duration.ofMillis(timeoutMs), condition::getAsBoolean);
    }

    @Override
    public void parallel(List<Runnable> branches) {
        var promises = new ArrayList<Promise<Void>>();
        for (var b : branches) promises.add(Async.procedure(b::run));
        Promise.allOf(promises).get(); // rethrows the first failure
    }

    private static RetryOptions retryOptions(RetryPolicy p) {
        var r = RetryOptions.newBuilder().setMaximumAttempts(p.maximumAttempts()); // 0 = unlimited
        if (p.initialIntervalMs() != null) r.setInitialInterval(Duration.ofMillis(p.initialIntervalMs()));
        if (p.backoffCoefficient() != null) r.setBackoffCoefficient(p.backoffCoefficient());
        if (p.maximumIntervalMs() != null) r.setMaximumInterval(Duration.ofMillis(p.maximumIntervalMs()));
        if (p.doNotRetry() != null && !p.doNotRetry().isEmpty()) r.setDoNotRetry(p.doNotRetry().toArray(String[]::new));
        return r.build();
    }

    private static ParentClosePolicy parentClose(String policy) {
        return switch (policy) {
            case "terminate" -> ParentClosePolicy.PARENT_CLOSE_POLICY_TERMINATE;
            case "abandon" -> ParentClosePolicy.PARENT_CLOSE_POLICY_ABANDON;
            case "requestCancel" -> ParentClosePolicy.PARENT_CLOSE_POLICY_REQUEST_CANCEL;
            default -> throw new IllegalArgumentException("Unknown parentClosePolicy " + policy);
        };
    }

    private static WorkflowIdReusePolicy idReuse(String policy) {
        return switch (policy) {
            case "allowDuplicate" -> WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE;
            case "allowDuplicateFailedOnly" -> WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE_FAILED_ONLY;
            case "rejectDuplicate" -> WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE;
            case "terminateIfRunning" -> WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_TERMINATE_IF_RUNNING;
            default -> throw new IllegalArgumentException("Unknown idReusePolicy " + policy);
        };
    }

    /** The innermost cause, as the handwritten workflows report it (QuoteToOrderWorkflowImpl.reasonOf). */
    private static Throwable innermost(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t;
    }

    private static String reasonOf(TemporalFailure e) {
        var t = innermost(e);
        var msg = t instanceof ApplicationFailure af ? af.getOriginalMessage() : t.getMessage();
        msg = msg == null ? e.getMessage() : msg;
        return msg == null ? "" : (msg.length() > MAX_REASON ? msg.substring(0, MAX_REASON) : msg);
    }

    private static String typeOf(TemporalFailure e) {
        return innermost(e) instanceof ApplicationFailure af && af.getType() != null ? af.getType() : "";
    }
}
