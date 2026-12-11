package com.foundgine.temporal.worker;

import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessInput;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowDescription;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStatus;
import com.foundgine.extensions.temporal.hosting.IFoundgineWorkflowClient;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import java.util.Objects;

/** Temporal SDK implementation of the framework-neutral Foundgine workflow-client seam. */
public final class TemporalFoundgineWorkflowClient implements IFoundgineWorkflowClient {
    private final WorkflowClient client;
    private final String taskQueue;

    public TemporalFoundgineWorkflowClient(WorkflowClient client, String taskQueue) {
        this.client = Objects.requireNonNull(client, "client");
        if (taskQueue == null || taskQueue.isBlank()) throw new IllegalArgumentException("Task queue is required.");
        this.taskQueue = taskQueue;
    }

    @Override
    public boolean start(String workflowId, FoundgineProcessInput input) {
        var options = WorkflowOptions.newBuilder()
                .setWorkflowId(workflowId)
                .setTaskQueue(taskQueue)
                .setWorkflowIdConflictPolicy(
                        io.temporal.api.enums.v1.WorkflowIdConflictPolicy.WORKFLOW_ID_CONFLICT_POLICY_FAIL)
                .setWorkflowIdReusePolicy(
                        io.temporal.api.enums.v1.WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE_FAILED_ONLY)
                .build();
        var workflow = client.newWorkflowStub(TemporalFoundgineProcessContract.class, options);
        try {
            WorkflowStub.fromTyped(workflow).start(input);
            return true;
        } catch (WorkflowExecutionAlreadyStarted duplicate) {
            return false;
        }
    }

    @Override
    public FoundgineWorkflowDescription describe(String workflowId) {
        var workflow = client.newWorkflowStub(TemporalFoundgineProcessContract.class, workflowId);
        var stub = WorkflowStub.fromTyped(workflow);
        final WorkflowExecutionStatus temporalStatus;
        try {
            temporalStatus = stub.describe().getStatus();
        } catch (WorkflowNotFoundException missing) {
            return null;
        }
        var status = mapStatus(temporalStatus);
        var process = status == FoundgineWorkflowStatus.RUNNING ? workflow.status() : null;
        return new FoundgineWorkflowDescription(workflowId, status, process);
    }

    @Override
    public boolean signalDecision(String workflowId, FoundgineApprovalDecision decision) {
        try {
            client.newWorkflowStub(TemporalFoundgineProcessContract.class, workflowId).decide(decision);
            return true;
        } catch (WorkflowNotFoundException missing) {
            return false;
        }
    }

    @Override
    public boolean cancel(String workflowId) {
        try {
            var workflow = client.newWorkflowStub(TemporalFoundgineProcessContract.class, workflowId);
            WorkflowStub.fromTyped(workflow).cancel();
            return true;
        } catch (WorkflowNotFoundException missing) {
            return false;
        }
    }

    private static FoundgineWorkflowStatus mapStatus(WorkflowExecutionStatus status) {
        return switch (status) {
            case WORKFLOW_EXECUTION_STATUS_RUNNING, WORKFLOW_EXECUTION_STATUS_CONTINUED_AS_NEW ->
                    FoundgineWorkflowStatus.RUNNING;
            case WORKFLOW_EXECUTION_STATUS_COMPLETED -> FoundgineWorkflowStatus.COMPLETED;
            case WORKFLOW_EXECUTION_STATUS_FAILED, WORKFLOW_EXECUTION_STATUS_TIMED_OUT ->
                    FoundgineWorkflowStatus.FAILED;
            case WORKFLOW_EXECUTION_STATUS_CANCELED, WORKFLOW_EXECUTION_STATUS_TERMINATED ->
                    FoundgineWorkflowStatus.CANCELED;
            default -> FoundgineWorkflowStatus.FAILED;
        };
    }
}
