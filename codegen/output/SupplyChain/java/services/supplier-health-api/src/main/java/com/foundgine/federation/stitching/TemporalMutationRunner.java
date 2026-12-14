package com.foundgine.federation.stitching;

import com.foundgine.federation.mutation.MutationPlanner;
import com.foundgine.federation.mutation.MutationRunner;
import com.foundgine.workflow.Json;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Starts and reads mutation workflows. The workflow id holds the tenant, so one tenant cannot reach another's mutation. After
 * Temporal drops a closed execution (namespace retention) its id can run again; the owners' step ledger keeps that harmless.
 */
public final class TemporalMutationRunner implements MutationRunner {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,64}"); // as MutationPlanner; no '/'

    private final WorkflowClient client;

    public TemporalMutationRunner(WorkflowClient client) { this.client = client; }

    static String workflowId(String tenant, String mutationId) {
        return MutationWorkflow.NAME + "/" + tenant + "/" + mutationId;
    }

    @Override
    public boolean start(String tenant, MutationPlanner.Prepared prepared) {
        var id = workflowId(tenant, prepared.mutationId());
        var stub = client.newWorkflowStub(MutationWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId(id)
                .setTaskQueue(MutationWorkflow.TASK_QUEUE)
                .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .build());
        var steps = prepared.steps().stream()
                .map(s -> new MutationWorkflow.StepInput(s.id(), s.service(), s.model(), Json.canonical(s.data()))).toList();
        try {
            WorkflowClient.start(stub::run, new MutationWorkflow.Input(
                    tenant, prepared.mutationId(), prepared.mutation(), prepared.fingerprint(), steps));
            return true;
        } catch (WorkflowExecutionAlreadyStarted duplicate) {
            return prepared.fingerprint().equals(client.newWorkflowStub(MutationWorkflow.class, id).fingerprint());
        }
    }

    @Override
    public Map<String, Object> status(String tenant, String mutationId) {
        if (!ID.matcher(mutationId).matches()) return null;
        try {
            return client.newWorkflowStub(MutationWorkflow.class, workflowId(tenant, mutationId)).status();
        } catch (WorkflowNotFoundException unknown) {
            return null;
        }
    }
}
