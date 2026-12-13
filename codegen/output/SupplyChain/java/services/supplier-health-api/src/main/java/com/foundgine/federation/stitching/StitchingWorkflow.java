package com.foundgine.federation.stitching;

import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/**
 * Long-running stitching loop of the composite owner. The workflow only schedules: all I/O is in activities, and all state is in
 * the service's database and Kafka offsets. Names match the C# worker so either CLI can signal either worker.
 */
@WorkflowInterface
public interface StitchingWorkflow {
    String NAME = "supplier-health-stitching";   // the generator writes <service>-stitching here
    String WORKFLOW_ID = NAME;
    String TASK_QUEUE = NAME;

    @WorkflowMethod(name = StitchingWorkflow.NAME)
    void run(StitchingInput input);

    @SignalMethod(name = "Reconcile")
    void reconcile();

    @SignalMethod(name = "Stop")
    void stop();
}
