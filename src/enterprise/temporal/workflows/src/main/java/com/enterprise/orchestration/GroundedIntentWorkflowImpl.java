package com.enterprise.orchestration;

import io.temporal.activity.ActivityOptions;
import io.temporal.activity.LocalActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic parent for grounded intent. CRM candidate discovery is an activity on the CRM queue;
 * ambiguity is held by this workflow and resumed by a signal, never by starting a second stitch workflow.
 */
public final class GroundedIntentWorkflowImpl implements GroundedIntentWorkflow {
    private static final Duration CLARIFICATION_TTL = Duration.ofHours(24);

    private GroundedIntent.Request request;
    private String state = "STARTED";
    private String question;
    private List<GroundedIntent.CustomerCandidate> candidateSnapshot = List.of();
    private List<LexicalGrounder.Trace> originalTrace = List.of();
    private OpenIntent.Result data;
    private GroundedIntent.Resolution lastResolution;
    private OpenIntent.Plan groundedPlan;
    private String groundedMessage;
    private Integer selectedCustomerId;
    private final Map<String, GroundedIntent.Resolution> processedSelections = new HashMap<>();

    @Override
    public GroundedIntent.Result execute(GroundedIntent.Request request) {
        this.request = request;
        state = "GROUNDING";
        var local = Workflow.newLocalActivityStub(GroundingActivities.class,
                LocalActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(10))
                        .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(2).build()).build());
        var grounded = local.ground(new GroundedIntent.GroundingRequest(
                request.text(), request.tenantId(), request.correlationId()));
        originalTrace = grounded.trace();
        groundedPlan = grounded.plan();
        groundedMessage = grounded.message();

        // Keep histories created by the previous grounded-intent implementation replayable. The legacy branch
        // reproduces its exact command sequence; only executions that record this marker use CRM candidate lookup.
        int ambiguityVersion = Workflow.getVersion("interactive-crm-ambiguity-v1",
                Workflow.DEFAULT_VERSION, 1);
        if (ambiguityVersion == Workflow.DEFAULT_VERSION) {
            if (grounded.status() != LexicalGrounder.Status.GROUNDED || grounded.plan() == null) {
                state = grounded.status().name();
                question = grounded.message();
                return new GroundedIntent.Result(grounded.status().name(), grounded.message(),
                        grounded.trace(), null, grounded.candidates());
            }
            state = "RUNNING";
            var legacyChild = Workflow.newChildWorkflowStub(OpenIntentStitchWorkflow.class,
                    ChildWorkflowOptions.newBuilder()
                            .setWorkflowId("open-intent-" + safe(request.correlationId())).build());
            data = legacyChild.stitch(grounded.plan());
            state = "COMPLETED";
            return new GroundedIntent.Result("COMPLETED", grounded.message(), grounded.trace(), data, List.of());
        }

        if (grounded.status() != LexicalGrounder.Status.GROUNDED || grounded.plan() == null) {
            state = "NEEDS_CLARIFICATION";
            question = grounded.message();
            return result(state, question, null);
        }

        // Candidate discovery is an external CRM operation and therefore always runs as an activity.
        var crm = Workflow.newActivityStub(CustomerResolutionActivities.class,
                ActivityOptions.newBuilder().setTaskQueue(Contracts.CRM_QUEUE)
                        .setStartToCloseTimeout(Duration.ofSeconds(10))
                        .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3)
                                .setInitialInterval(Duration.ofSeconds(1)).build()).build());
        candidateSnapshot = List.copyOf(crm.search(new GroundedIntent.CustomerCandidateRequest(
                request.tenantId(), grounded.customerName())));
        var candidateTrace = new ArrayList<>(originalTrace);
        candidateTrace.add(new LexicalGrounder.Trace("L8", grounded.customerName(),
                candidateSnapshot.size() + " tenant-scoped CRM candidates",
                "Candidate snapshot returned by the CRM activity; customer IDs are selectors, not authorization grants"));
        originalTrace = List.copyOf(candidateTrace);

        if (candidateSnapshot.isEmpty()) {
            state = "NO_MATCH";
            question = "No CRM customer matched '" + grounded.customerName() + "'.";
            return result(state, question, null);
        }

        int customerId;
        if (candidateSnapshot.size() == 1) {
            customerId = candidateSnapshot.get(0).customerId();
            state = "RESOLVING";
        } else {
            state = "NEEDS_CLARIFICATION";
            question = "Which " + grounded.customerName() + " customer do you mean?";
            boolean selected = Workflow.await(CLARIFICATION_TTL, () -> selectedCustomerId != null);
            if (!selected) {
                state = "EXPIRED";
                question = "The customer clarification window expired. Submit the business intent again.";
                return result(state, question, null);
            }
            customerId = selectedCustomerId;
        }

        return runStitch(request, customerId);
    }

    private GroundedIntent.Result runStitch(GroundedIntent.Request request, int customerId) {
        // The selection ID is injected into the plan after deterministic lexical resolution. The original trace is
        // retained and augmented; it is not replaced by the second grounding pass.
        // The selected id is bound into the plan recorded by the grounding local activity. The workflow never re-grounds,
        // so replay does not depend on the vocabulary a worker carries.
        var trace = new ArrayList<>(originalTrace);
        trace.add(new LexicalGrounder.Trace("L8", String.valueOf(groundedPlan.input().get("customerName")),
                "CRM customer id " + customerId,
                "Selected candidate is bound to the original tenant-scoped candidate snapshot"));
        OpenIntent.Plan boundPlan;
        try {
            boundPlan = LexicalGrounder.bindSelection(groundedPlan, customerId);
        } catch (IllegalStateException e) {
            state = "UNSUPPORTED";
            question = e.getMessage();
            return new GroundedIntent.Result(state, question, List.copyOf(trace), null, List.of());
        }

        var child = Workflow.newChildWorkflowStub(OpenIntentStitchWorkflow.class,
                ChildWorkflowOptions.newBuilder()
                        .setWorkflowId("open-intent-" + safe(request.correlationId())).build());
        state = "RUNNING";
        try {
            data = child.stitch(boundPlan);
            state = "COMPLETED";
            question = null;
            return new GroundedIntent.Result(state, groundedMessage, List.copyOf(trace), data, List.of());
        } catch (RuntimeException failure) {
            state = "FAILED";
            question = failure.getMessage() == null ? "The grounded workflow failed." : failure.getMessage();
            return new GroundedIntent.Result(state, question, List.copyOf(trace), null, List.of());
        }
    }

    @Override
    public void resolveBusinessIntent(GroundedIntent.Selection selection) {
        if (selection == null) {
            lastResolution = new GroundedIntent.Resolution("", -1, "REJECTED", "A non-empty requestId is required.");
            return;
        }
        var prior = selection.requestId() == null ? null : processedSelections.get(selection.requestId());
        var context = new ClarificationRules.Context(Workflow.getInfo().getWorkflowId(), request.tenantId(),
                request.initiator(), state,
                candidateSnapshot.stream().map(GroundedIntent.CustomerCandidate::customerId).toList(),
                prior == null ? null : new ClarificationRules.Prior(prior.customerId(), prior.status()));
        var decision = ClarificationRules.decide(context, new ClarificationRules.Selection(
                selection.requestId(), selection.workflowRef(), selection.tenantId(), selection.callerId(),
                selection.customerId()));
        switch (decision.outcome()) {
            case REPLAY -> lastResolution = prior;
            case ACCEPT -> {
                state = "RESOLVING";
                selectedCustomerId = selection.customerId();
                lastResolution = new GroundedIntent.Resolution(selection.requestId(), selection.customerId(),
                        "ACCEPTED", decision.message());
                processedSelections.put(selection.requestId(), lastResolution);
            }
            case REJECT -> {
                lastResolution = new GroundedIntent.Resolution(selection.requestId() == null ? "" : selection.requestId(),
                        selection.customerId(), "REJECTED", decision.message());
                if (!decision.authorizationFailure()) processedSelections.put(selection.requestId(), lastResolution);
            }
        }
    }

    @Override
    public GroundedIntent.StatusView status() {
        return new GroundedIntent.StatusView(state, question, candidateSnapshot, originalTrace, data,
                Workflow.getInfo().getWorkflowId(), request == null ? null : request.tenantId(),
                request == null ? null : request.initiator(), lastResolution);
    }

    private GroundedIntent.Result result(String status, String message, OpenIntent.Result data) {
        return new GroundedIntent.Result(status, message, originalTrace, data, List.of());
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "unspecified";
        return value.replaceAll("[^A-Za-z0-9_-]", "-");
    }
}
