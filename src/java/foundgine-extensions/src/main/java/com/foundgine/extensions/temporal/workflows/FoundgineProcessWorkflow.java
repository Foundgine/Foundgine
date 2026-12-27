package com.foundgine.extensions.temporal.workflows;

import com.foundgine.extensions.temporal.activities.FoundgineActivityFailureException;
import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookContext;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessInput;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessResult;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessState;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessStatus;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessStep;
import com.foundgine.extensions.temporal.contracts.FoundgineDomainMetadataStatus;
import com.foundgine.extensions.temporal.contracts.FoundgineFederatedWorkflowContext;
import com.foundgine.workflow.IntentDomainMetadata;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generic saga-style process: ordered steps, optional human-approval gates, reverse-order compensation on failure or
 * cancellation. ERP/CRM processes (order, onboarding, invoicing, ...) are process definitions. Java implementation corresponding to
 * {@code FoundgineProcessWorkflow}; the code is deterministic and talks only to its
 * {@link IFoundgineProcessWorkflowContext}. Signals and queries may arrive on other threads, so state is guarded.
 */
public final class FoundgineProcessWorkflow {
    private final Map<String, List<FoundgineApprovalDecision>> decisions = new HashMap<>();
    private final List<String> completed = new ArrayList<>();
    private final List<String> compensated = new ArrayList<>();
    private String state = FoundgineProcessState.RUNNING;
    private String process = "";
    private String currentStep;
    private String pendingApproval;
    private String failure;
    private List<IntentDomainMetadata.Document> domainMetadata = List.of();

    /** Query {@code status}. */
    public synchronized FoundgineProcessStatus getStatus() {
        return new FoundgineProcessStatus(process, state, currentStep, completed, compensated, pendingApproval, failure, metadataStatus());
    }

    /** Signal {@code decision}. The first acceptable decision per step wins, so retries are harmless. */
    public synchronized void decide(FoundgineApprovalDecision decision) {
        decisions.computeIfAbsent(decision.step(), k -> new ArrayList<>()).add(decision);
    }

    /** The first decision that counts: any rejection, or an approval from someone allowed to give it. */
    private synchronized FoundgineApprovalDecision accepted(String step, String initiator, boolean separate) {
        for (var d : decisions.getOrDefault(step, List.of())) {
            if (!separate || !d.approved()
                    || (d.decidedBy() != null && !d.decidedBy().isBlank() && !d.decidedBy().equals(initiator)))
                return d;
        }
        return null;
    }

    private synchronized void setState(String newState) { state = newState; }

    private synchronized void setFailure(String message) { failure = message; }

    public FoundgineProcessResult run(FoundgineProcessInput input, IFoundgineProcessWorkflowContext ctx) {
        synchronized (this) { process = input.definition().name(); }
        var outputs = new LinkedHashMap<String, String>();
        var executed = new ArrayList<FoundgineProcessStep>();
        var hooks = new HookState();
        try {
            // Network discovery is delegated to the activity context; the returned snapshot is persisted in history.
            synchronized (this) { domainMetadata = List.copyOf(ctx.discoverDomainMetadata(input.activityPolicy())); }
            validateExpectedMetadata(input.definition().expectedDomainMetadata());
            if (input.intentHooks()) {
                hooks.beforeStarted = true;
                runHook(input, ctx, FoundgineIntentHookContext.BEFORE, outputs, null, true);
            }
            for (var step : input.definition().steps()) {
                synchronized (this) { currentStep = step.name(); }

                if (step.requiresApproval()) {
                    synchronized (this) {
                        state = FoundgineProcessState.AWAITING_APPROVAL;
                        pendingApproval = step.name();
                    }
                    boolean separate = ctx.enforceInitiatorSeparation() && !step.allowInitiatorApproval();
                    boolean decided = ctx.waitCondition(
                            () -> accepted(step.name(), input.initiator(), separate) != null, step.approvalTimeout());
                    synchronized (this) { pendingApproval = null; }
                    var decision = decided ? accepted(step.name(), input.initiator(), separate) : null;
                    if (decision == null || !decision.approved()) {
                        var reason = decision == null ? "Approval timed out."
                                : (decision.reason() != null ? decision.reason() : "Rejected.");
                        setFailure(reason);
                        compensate(input, executed, outputs, ctx);
                        afterQuietly(input, ctx, hooks, outputs, FoundgineProcessState.REJECTED);
                        setState(FoundgineProcessState.REJECTED);
                        return new FoundgineProcessResult(FoundgineProcessState.REJECTED, outputs, reason, metadataStatus());
                    }
                    setState(FoundgineProcessState.RUNNING);
                }

                var result = ctx.executeActivity(request(input, step, outputs, false),
                        input.activityPolicy(), true);
                validateActivityMetadata(step, result);
                outputs.put(step.name(), result.outputJson());
                executed.add(step);
                synchronized (this) { completed.add(step.name()); }
            }
            if (input.definition().federation() != null) {
                try {
                    outputs.put(input.definition().federation().outputEntity(),
                            FoundgineFederatedOutputStitcher.stitch(input.definition(), outputs));
                } catch (RuntimeException ex) {
                    throw new FoundgineActivityFailureException(ex.getMessage(), ex, "FederatedStitchingFailed", true);
                }
            }
            synchronized (this) { currentStep = null; }
            if (hooks.beforeStarted) {
                try {
                    runHook(input, ctx, FoundgineIntentHookContext.AFTER, outputs, FoundgineProcessState.COMPLETED, true);
                    hooks.afterDone = true;
                } catch (FoundgineActivityFailureException ex) {
                    hooks.afterDone = true; // it failed: compensate, but do not invoke it a second time
                    throw ex;
                }
            }
            setState(FoundgineProcessState.COMPLETED);
            return new FoundgineProcessResult(FoundgineProcessState.COMPLETED, outputs, null, metadataStatus());
        } catch (FoundgineWorkflowCancelledException ex) {
            setFailure("Cancelled.");
            compensate(input, executed, outputs, ctx);
            afterQuietly(input, ctx, hooks, outputs, FoundgineProcessState.CANCELLED);
            setState(FoundgineProcessState.CANCELLED);
            throw ex; // preserve the Cancelled status
        } catch (FoundgineActivityFailureException ex) {
            var message = ex.getMessage();
            setFailure(message);
            compensate(input, executed, outputs, ctx);
            afterQuietly(input, ctx, hooks, outputs, FoundgineProcessState.FAILED);
            setState(FoundgineProcessState.FAILED);
            throw new FoundgineProcessFailedException(message, ex);
        }
    }

    private static final class HookState {
        boolean beforeStarted;
        boolean afterDone;
    }

    private void runHook(FoundgineProcessInput input, IFoundgineProcessWorkflowContext ctx, String phase,
            Map<String, String> outputs, String outcome, boolean cancellable) {
        FoundgineIntentHookRequest request;
        synchronized (this) {
            request = new FoundgineIntentHookRequest(phase, input, outputs, completed, compensated, metadataStatus(),
                    outcome, failure);
        }
        ctx.executeIntentHook(request, input.activityPolicy(), cancellable);
    }

    /** The after hook for unsuccessful intents. Its own failure stays in history and never masks the cause. */
    private void afterQuietly(FoundgineProcessInput input, IFoundgineProcessWorkflowContext ctx, HookState hooks,
            Map<String, String> outputs, String outcome) {
        if (!hooks.beforeStarted || hooks.afterDone) return;
        hooks.afterDone = true;
        try {
            runHook(input, ctx, FoundgineIntentHookContext.AFTER, outputs, outcome, false);
        } catch (FoundgineActivityFailureException ignored) {
            // the intent already has its terminal cause
        }
    }

    private void compensate(FoundgineProcessInput input, List<FoundgineProcessStep> executed,
            Map<String, String> outputs, IFoundgineProcessWorkflowContext ctx) {
        if (executed.isEmpty()) return;
        setState(FoundgineProcessState.COMPENSATING);
        for (int i = executed.size() - 1; i >= 0; i--) {
            var step = executed.get(i);
            if (step.compensationOperation() == null) continue;
            try {
                // not cancellable: compensation must still run when the workflow itself was cancelled
                var compensationResult = ctx.executeActivity(request(input, step, outputs, true),
                        input.activityPolicy(), false);
                validateActivityMetadata(step, compensationResult);
                synchronized (this) { compensated.add(step.name()); }
            } catch (FoundgineActivityFailureException ignored) {
                // keep unwinding the remaining steps; the process still ends Failed/Cancelled with the cause recorded
            }
        }
    }

    private synchronized List<FoundgineDomainMetadataStatus> metadataStatus() {
        return domainMetadata.stream().map(x -> new FoundgineDomainMetadataStatus(
                x.domain(), x.metadataVersion(), x.fingerprint())).toList();
    }

    private void validateActivityMetadata(FoundgineProcessStep step, FoundgineOperationResult result) {
        if (step.integration() == null || step.integration().isBlank()) return;
        var envelope = result.metadata();
        if (envelope == null)
            throw new FoundgineActivityFailureException("Integration activity '" + step.name()
                    + "' did not return its intent domain metadata envelope.", null, "ActivityMetadataMissing", true);
        if (step.grounding() != null && !step.grounding().domain().equalsIgnoreCase(envelope.domain()))
            throw new FoundgineActivityFailureException("Integration activity '" + step.name()
                    + "' returned metadata for a domain other than its grounded owner.", null, "ActivityMetadataDomainMismatch", true);
        var snapshot = domainMetadata.stream().filter(x -> x.domain().equalsIgnoreCase(envelope.domain())).findFirst().orElse(null);
        if (snapshot == null)
            throw new FoundgineActivityFailureException("Integration activity '" + step.name()
                    + "' returned metadata for an undiscovered domain.", null, "ActivityMetadataDomainUnknown", true);
        try {
            IntentDomainMetadata.validateActivityEnvelope(envelope, snapshot, step.integration());
        } catch (IllegalArgumentException ex) {
            throw new FoundgineActivityFailureException("Integration activity '" + step.name()
                    + "' returned metadata outside the pinned workflow snapshot.", ex, "ActivityMetadataInvalid", true);
        }
    }

    private void validateExpectedMetadata(List<FoundgineDomainMetadataStatus> expected) {
        for (var item : expected) {
            var actual = domainMetadata.stream().filter(x -> x.domain().equalsIgnoreCase(item.domain())).findFirst().orElse(null);
            if (actual == null || !actual.metadataVersion().equals(item.metadataVersion())
                    || !actual.fingerprint().equals(item.fingerprint()))
                throw new FoundgineActivityFailureException("Domain metadata for '" + item.domain()
                        + "' changed after intent compilation; the workflow plan is stale.", null,
                        "WorkflowPlanMetadataStale", true);
        }
    }

    private static FoundgineOperationRequest request(FoundgineProcessInput input, FoundgineProcessStep step,
            Map<String, String> outputs, boolean compensation) {
        return new FoundgineOperationRequest(compensation ? step.compensationOperation() : step.operation(),
                input.tenantId(), input.initiator(), input.correlationId(), input.payloadJson(), outputs,
                compensation, step.integration(), step.grounding(), input.definition().federation());
    }
}
