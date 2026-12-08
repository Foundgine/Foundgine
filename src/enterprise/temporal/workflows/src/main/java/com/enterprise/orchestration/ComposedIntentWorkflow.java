package com.enterprise.orchestration;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Composes inbound per-domain intents and runs them through {@link OpenIntentStitchWorkflow}. Read-only. */
@WorkflowInterface
public interface ComposedIntentWorkflow {
    @WorkflowMethod(name = "ComposedIntentWorkflow")
    InboundIntent.Result run(InboundIntent.Request request);
}
