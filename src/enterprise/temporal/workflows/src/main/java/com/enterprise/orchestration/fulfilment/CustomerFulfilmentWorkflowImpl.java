package com.enterprise.orchestration.fulfilment;

import com.enterprise.orchestration.OpenIntent;
import com.enterprise.orchestration.OpenIntentActivities;
import com.foundgine.workflow.StitchSession;
import com.foundgine.workflow.StitchSession.DomainReadResponse;
import com.foundgine.workflow.StitchSession.StitchedResult;
import com.foundgine.workflow.StitchingException;
import com.foundgine.workflow.WorkflowModel;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.Promise;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The workflow adds only the I/O: planning and stitching are pure calls into the foundgine-workflow library. The model is
 * built from vocabularies packaged with the worker, so replay sees what the first execution saw; a change to those
 * vocabularies is a workflow versioning change (use {@code Workflow.getVersion} or a new workflow type). The tenant comes
 * from the input, which the caller takes from the authenticated identity; it is never part of a plan.
 */
public class CustomerFulfilmentWorkflowImpl implements CustomerFulfilmentWorkflow {
    private static final class Models {
        static final WorkflowModel MODEL = OrderToCashWorkflowModel.create();
    }

    private final Map<String, OpenIntentActivities> stubs = new HashMap<>();

    @Override
    public StitchedResult run(Input input) {
        StitchSession session;
        try {
            var graph = OrderToCashWorkflowModel.customerFulfilment(Models.MODEL, input.customerId());
            session = new StitchSession(Models.MODEL, graph);
        } catch (StitchingException e) {
            throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "InvalidPlan");
        }

        while (!session.isComplete()) {
            var wave = session.next();
            if (wave.isEmpty()) throw ApplicationFailure.newNonRetryableFailure("The plan cannot make progress.", "StitchStalled");

            // A wave is every read whose parent has answered; the reads run in parallel.
            var pending = new ArrayList<Promise<OpenIntent.FragmentResult>>();
            for (var read : wave)
                pending.add(Async.function(stub(read.taskQueue())::read,
                    new OpenIntent.FragmentRequest(1, input.tenantId(), input.correlationId(), read.nodeId(), read.toIntent())));
            Promise.allOf(pending).get();

            try {
                for (int i = 0; i < wave.size(); i++)
                    session.accept(wave.get(i), new DomainReadResponse(wave.get(i).nodeId(), rowsOf(wave.get(i).nodeId(), pending.get(i).get())));
            } catch (StitchingException e) {
                throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "StitchRejected");
            }
        }
        return session.result();
    }

    private static List<Map<String, Object>> rowsOf(String nodeId, OpenIntent.FragmentResult result) {
        var data = result == null ? null : result.data();
        if (data == null || !(data.get("rows") instanceof List<?> raw))
            throw new StitchingException("Read " + nodeId + " answered without a rows list.");
        var rows = new ArrayList<Map<String, Object>>();
        for (var item : raw) {
            if (!(item instanceof Map<?, ?> m)) throw new StitchingException("Read " + nodeId + " answered a row that is not an object.");
            var row = new java.util.LinkedHashMap<String, Object>();
            m.forEach((k, v) -> row.put(String.valueOf(k), v));
            rows.add(row);
        }
        return rows;
    }

    private OpenIntentActivities stub(String taskQueue) {
        return stubs.computeIfAbsent(taskQueue, q -> Workflow.newActivityStub(OpenIntentActivities.class,
            ActivityOptions.newBuilder().setTaskQueue(q)
                .setStartToCloseTimeout(Duration.ofSeconds(30))
                .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).setDoNotRetry("IntentRejected", "Unauthorized").build())
                .build()));
    }
}
