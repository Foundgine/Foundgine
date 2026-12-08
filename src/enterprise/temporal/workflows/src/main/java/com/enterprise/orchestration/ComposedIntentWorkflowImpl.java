package com.enterprise.orchestration;

import io.temporal.activity.LocalActivityOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.List;
import java.util.Map;

public class ComposedIntentWorkflowImpl implements ComposedIntentWorkflow {
    @Override
    public InboundIntent.Result run(InboundIntent.Request request) {
        var composed = Workflow.newLocalActivityStub(ComposeActivities.class, LocalActivityOptions.newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(10)).build()).compose(request);
        if (composed.rejection() != null)
            throw ApplicationFailure.newNonRetryableFailure(composed.rejection(), "IntentNotComposable");

        var stitched = Workflow.newChildWorkflowStub(OpenIntentStitchWorkflow.class, ChildWorkflowOptions.newBuilder()
                .setWorkflowId(Workflow.getInfo().getWorkflowId() + "-stitch").build()).stitch(composed.plan());

        var truncated = composed.plan().fragments().stream()
                .filter(f -> rows(stitched.results().get(f.id())) >= ((Number) f.intent().get("take")).intValue())
                .map(OpenIntent.Fragment::id).toList();
        return new InboundIntent.Result(stitched.status(), stitched.order(), stitched.results(), truncated,
                composed.vocabulary());
    }

    private static int rows(Object data) {
        return data instanceof Map<?, ?> m && m.get("rows") instanceof List<?> list ? list.size() : 0;
    }
}
