package com.foundgine.temporal.worker;

import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookRequest;
import com.foundgine.extensions.temporal.workflows.FoundgineProcessFailedException;
import io.temporal.failure.ApplicationFailure;
import com.foundgine.extensions.temporal.activities.FoundgineActivityFailureException;
import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessInput;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessResult;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessStatus;
import com.foundgine.extensions.temporal.workflows.FoundgineProcessWorkflow;
import com.foundgine.extensions.temporal.workflows.FoundgineWorkflowCancelledException;
import com.foundgine.extensions.temporal.workflows.IFoundgineProcessWorkflowContext;
import com.foundgine.extensions.temporal.contracts.FoundgineActivityPolicy;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.workflow.IntentDomainMetadata;
import io.temporal.activity.ActivityOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.CanceledFailure;
import io.temporal.common.RetryOptions;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Bridges the framework-neutral process engine to Temporal's deterministic workflow APIs. */
public final class TemporalFoundgineProcessWorkflow implements TemporalFoundgineProcessContract {
    private final FoundgineProcessWorkflow process = new FoundgineProcessWorkflow();

    @Override
    public FoundgineProcessResult run(FoundgineProcessInput input) {
        try {
            return process.run(input, new TemporalContext(input.activityPolicy()));
        } catch (FoundgineWorkflowCancelledException cancelled) {
            // The framework-neutral engine has completed detached compensation; now report
            // Temporal's native cancellation outcome rather than a generic workflow failure.
            throw new CanceledFailure(cancelled.getMessage());
        } catch (FoundgineProcessFailedException failed) {
            // A plain RuntimeException would only fail the workflow task, which Temporal retries indefinitely.
            throw ApplicationFailure.newNonRetryableFailure(failed.getMessage(), "ProcessFailed");
        }
    }

    @Override public void decide(FoundgineApprovalDecision decision) { process.decide(decision); }
    @Override public FoundgineProcessStatus status() { return process.getStatus(); }

    private final class TemporalContext implements IFoundgineProcessWorkflowContext {
        private final FoundgineActivityPolicy policy;
        private TemporalContext(FoundgineActivityPolicy policy) { this.policy = policy; }

        @Override
        public List<IntentDomainMetadata.Document> discoverDomainMetadata(FoundgineActivityPolicy ignored) {
            try {
                return Workflow.newActivityStub(TemporalFoundgineActivityContract.class, options(policy))
                        .discoverDomainMetadata(policy);
            } catch (CanceledFailure cancelled) {
                throw new FoundgineWorkflowCancelledException();
            } catch (ActivityFailure failure) {
                if (isCancellation(failure)) throw new FoundgineWorkflowCancelledException();
                throw activityFailure("Domain metadata discovery failed", failure);
            }
        }

        @Override
        public FoundgineOperationResult executeActivity(FoundgineOperationRequest request,
                FoundgineActivityPolicy ignored, boolean cancellable) {
            final FoundgineOperationResult[] result = new FoundgineOperationResult[1];
            Runnable call = () -> {
                try { result[0] = Workflow.newActivityStub(TemporalFoundgineActivityContract.class, options(policy)).execute(request); }
                catch (CanceledFailure cancelled) { throw new FoundgineWorkflowCancelledException(); }
                catch (ActivityFailure failure) {
                    if (isCancellation(failure)) throw new FoundgineWorkflowCancelledException();
                    throw activityFailure("Foundgine operation failed", failure);
                }
            };
            if (cancellable) call.run(); else Workflow.newDetachedCancellationScope(call).run();
            return result[0];
        }

        @Override
        public void executeIntentHook(FoundgineIntentHookRequest request, FoundgineActivityPolicy ignored,
                boolean cancellable) {
            Runnable call = () -> {
                try {
                    Workflow.newActivityStub(TemporalFoundgineActivityContract.class, options(policy))
                            .executeIntentHook(request);
                }
                catch (CanceledFailure cancelled) { throw new FoundgineWorkflowCancelledException(); }
                catch (ActivityFailure failure) {
                    if (isCancellation(failure)) throw new FoundgineWorkflowCancelledException();
                    throw activityFailure("Foundgine intent hook failed", failure);
                }
            };
            if (cancellable) call.run(); else Workflow.newDetachedCancellationScope(call).run();
        }

        @Override
        public boolean enforceInitiatorSeparation() {
            return Workflow.getVersion("foundgine-initiator-approval", Workflow.DEFAULT_VERSION, 1) != Workflow.DEFAULT_VERSION;
        }

        @Override
        public boolean waitCondition(BooleanSupplier condition, Duration timeout) {
            try {
                if (timeout == null) { Workflow.await(condition::getAsBoolean); return true; }
                return Workflow.await(timeout, condition::getAsBoolean);
            } catch (CanceledFailure cancelled) {
                throw new FoundgineWorkflowCancelledException();
            }
        }
    }

    private static ActivityOptions options(FoundgineActivityPolicy policy) {
        var builder = ActivityOptions.newBuilder()
                .setStartToCloseTimeout(policy.startToCloseTimeout());
        var retry = RetryOptions.newBuilder().setMaximumAttempts(policy.maximumAttempts());
        if (policy.initialInterval() != null) retry.setInitialInterval(policy.initialInterval());
        if (policy.maximumInterval() != null) retry.setMaximumInterval(policy.maximumInterval());
        builder.setRetryOptions(retry.build());
        return builder.build();
    }

    private static boolean isCancellation(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof CanceledFailure) return true;
        }
        return false;
    }

    private static FoundgineActivityFailureException activityFailure(String message, ActivityFailure failure) {
        return new FoundgineActivityFailureException(message + ": " + failure.getMessage(), failure,
                "TemporalActivityFailure", true);
    }
}
