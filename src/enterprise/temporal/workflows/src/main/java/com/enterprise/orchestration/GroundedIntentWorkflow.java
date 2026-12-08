package com.enterprise.orchestration;

import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface GroundedIntentWorkflow {
    @WorkflowMethod(name = "GroundedIntentWorkflow")
    GroundedIntent.Result execute(GroundedIntent.Request request);

    @QueryMethod(name = "status")
    GroundedIntent.StatusView status();

    @SignalMethod(name = "resolveBusinessIntent")
    void resolveBusinessIntent(GroundedIntent.Selection selection);
}
