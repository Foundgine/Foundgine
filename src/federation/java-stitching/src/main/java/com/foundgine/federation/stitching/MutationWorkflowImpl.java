package com.foundgine.federation.stitching;

import com.foundgine.federation.mutation.MutationSaga;
import com.foundgine.federation.mutation.Step;
import com.foundgine.federation.mutation.StepPort;
import com.foundgine.federation.mutation.StepRejectedException;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Runs {@link MutationSaga} durably: every owner call is an activity. */
public class MutationWorkflowImpl implements MutationWorkflow {
    // An apply gives up after a few minutes and is compensated. A compensation keeps trying for about two hours before the
    // saga reports COMPENSATION_FAILED. A refusal by the owner (4xx) is never retried.
    private final MutationActivities applying = stub(8, Duration.ofSeconds(30));
    private final MutationActivities compensating = stub(30, Duration.ofMinutes(5));

    private String fingerprint;
    private Map<String, Object> status = Map.of("status", "RUNNING");

    private static MutationActivities stub(int attempts, Duration maximumInterval) {
        return Workflow.newActivityStub(MutationActivities.class, ActivityOptions.newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(60))
                .setRetryOptions(RetryOptions.newBuilder()
                        .setInitialInterval(Duration.ofSeconds(1))
                        .setMaximumInterval(maximumInterval)
                        .setMaximumAttempts(attempts)
                        .setDoNotRetry(StepRejectedException.class.getName())
                        .build())
                .build());
    }

    @Override
    public Map<String, Object> run(Input input) {
        fingerprint = input.fingerprint();
        status = Map.of("mutationId", input.mutationId(), "mutation", input.mutation(), "status", "RUNNING");

        var inputs = new LinkedHashMap<String, StepInput>();
        var steps = input.steps().stream().map(s -> {
            inputs.put(s.id(), s);
            return new Step(s.id(), s.service(), s.model(), SyncPlan.map(Json.parse(s.data())));
        }).toList();

        status = MutationSaga.run(new StepPort() {
            @Override
            public String apply(String tenant, String mutationId, Step step) {
                return call(() -> applying.apply(tenant, mutationId, inputs.get(step.id())));
            }

            @Override
            public boolean compensate(String tenant, String mutationId, Step step) {
                // Detached: cancelling the workflow must not cancel the undo.
                var removed = new boolean[1];
                Workflow.newDetachedCancellationScope(() ->
                        removed[0] = call(() -> compensating.compensate(tenant, mutationId, inputs.get(step.id())))).run();
                return removed[0];
            }
        }, input.tenant(), input.mutationId(), input.mutation(), steps);
        return status;
    }

    /** Replaces Temporal's wrapper with the owner's own reason, which is what the caller should read. */
    private static <T> T call(Supplier<T> activity) {
        try {
            return activity.get();
        } catch (ActivityFailure failure) {
            if (failure.getCause() instanceof ApplicationFailure reason)
                throw new IllegalStateException(reason.getOriginalMessage());
            throw failure;
        }
    }

    @Override public String fingerprint() { return fingerprint; }

    @Override public Map<String, Object> status() { return status; }
}
