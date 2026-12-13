package com.foundgine.federation.stitching;

import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.workflow.Workflow;

import java.time.Duration;

public class StitchingWorkflowImpl implements StitchingWorkflow {
    private boolean reconcileRequested;
    private boolean stopRequested;

    private final StitchingActivities activities = Workflow.newActivityStub(StitchingActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofMinutes(2))
                    .setRetryOptions(RetryOptions.newBuilder()
                            .setInitialInterval(Duration.ofSeconds(1))
                            .setMaximumInterval(Duration.ofMinutes(1))
                            .build())
                    .build());

    @Override public void reconcile() { reconcileRequested = true; }

    @Override public void stop() { stopRequested = true; }

    @Override
    public void run(StitchingInput input) {
        Long lastReconciled = input.lastReconciledEpochMs;
        var reconcileEvery = Duration.ofMinutes(input.reconcileMinutes).toMillis();

        for (int cycle = 0; cycle < input.cyclesPerRun && !stopRequested && !Workflow.getInfo().isContinueAsNewSuggested(); cycle++) {
            if (reconcileRequested || lastReconciled == null || Workflow.currentTimeMillis() - lastReconciled >= reconcileEvery) {
                reconcileRequested = false;
                activities.requestSnapshots();
                lastReconciled = Workflow.currentTimeMillis();
            }
            activities.stitchBatch();
            activities.checkCompleteness();
            activities.publishCompositeEvents();
            Workflow.await(Duration.ofSeconds(input.intervalSeconds), () -> reconcileRequested || stopRequested);
        }

        if (stopRequested) return;
        Workflow.continueAsNew(input.withLastReconciled(lastReconciled));
    }
}
