package com.enterprise.orchestration;

import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Runs a stitched open-intent read plan across domains. Read-only: nothing is written, so there is nothing to compensate. */
@WorkflowInterface
public interface OpenIntentStitchWorkflow {
    @WorkflowMethod(name = "OpenIntentStitchWorkflow")
    OpenIntent.Result stitch(OpenIntent.Plan plan);

    @QueryMethod
    String status();
}
