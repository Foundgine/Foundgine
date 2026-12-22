package com.foundgine.federation.stitching;

import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.List;
import java.util.Map;

/** One execution per (tenant, mutationId). A C# worker must use the same type, query, task queue and input names. */
@WorkflowInterface
public interface MutationWorkflow {
    String NAME = "foundgine-mutation";
    String TASK_QUEUE = NAME;

    /**
     * One step as it is kept in workflow history. {@code data} is canonical JSON text, so that decimals are not turned into
     * doubles by the payload converter.
     */
    record StepInput(String id, String service, String model, String data) {}

    /** Input of one execution. No credential is ever part of it. */
    record Input(String tenant, String mutationId, String mutation, String fingerprint, List<StepInput> steps) {}

    @WorkflowMethod(name = MutationWorkflow.NAME)
    Map<String, Object> run(Input input);

    @QueryMethod(name = "Fingerprint")
    String fingerprint();

    /** {@code {status: RUNNING}} until the saga has finished, then its result. */
    @QueryMethod(name = "Status")
    Map<String, Object> status();
}
