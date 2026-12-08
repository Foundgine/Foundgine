package com.enterprise.orchestration;

import io.temporal.activity.ActivityOptions;
import io.temporal.activity.LocalActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.Promise;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Interprets a plan: fragments in the same dependency wave run in parallel, a later wave sees earlier results through
 * its bindings. The only logic here is ordering and substitution (see {@link IntentStitcher}); which domain operation
 * runs, and whether the caller may use it, is decided inside the domain. A failed fragment ends the workflow Failed.
 * Sibling reads already in flight are harmless: they only read.
 */
public class OpenIntentStitchWorkflowImpl implements OpenIntentStitchWorkflow {
    /** Only for histories started before the registry was recorded. New domains are registered in the composition. */
    private static final Map<String, String> LEGACY_QUEUES = Map.of("erp", Contracts.ERP_QUEUE, "crm", Contracts.CRM_QUEUE);

    private final Map<String, OpenIntentActivities> stubs = new HashMap<>();
    private String status = "Started";
    private Map<String, String> domainQueues;

    @Override
    public OpenIntent.Result stitch(OpenIntent.Plan plan) {
        domainQueues = registeredDomains();
        boolean skipEmpty = Workflow.getVersion("skip-empty-fanout-v1", Workflow.DEFAULT_VERSION, 1) != Workflow.DEFAULT_VERSION;
        List<List<OpenIntent.Fragment>> waves;
        try {
            waves = IntentStitcher.waves(plan, domainQueues.keySet());
        } catch (IntentStitcher.StitchException e) {
            status = "Failed";
            throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "InvalidIntentPlan");
        }

        var scope = new LinkedHashMap<String, Object>();
        scope.put(IntentStitcher.INPUT, plan.input() == null ? Map.of() : plan.input());
        var results = new LinkedHashMap<String, Object>();
        var order = new ArrayList<String>();

        for (var wave : waves) {
            status = "Running:" + String.join(",", wave.stream().map(OpenIntent.Fragment::id).toList());
            var pending = new ArrayList<Promise<OpenIntent.FragmentResult>>();
            for (var f : wave) {
                Map<String, Object> bound;
                try {
                    if (skipEmpty && IntentStitcher.hasEmptyFanOut(f.intent(), scope)) {
                        pending.add(null); // answered below without calling the domain
                        continue;
                    }
                    bound = IntentStitcher.bind(f.intent(), scope);
                } catch (IntentStitcher.StitchException e) {
                    status = "Failed";
                    throw ApplicationFailure.newNonRetryableFailure(
                            "Fragment '" + f.id() + "': " + e.getMessage(), "IntentBindingFailed");
                }
                var request = new OpenIntent.FragmentRequest(1, plan.tenantId(), plan.correlationId(), f.id(), bound);
                pending.add(Async.function(stub(f.domain())::read, request));
            }
            for (int i = 0; i < wave.size(); i++) {
                var f = wave.get(i);
                try {
                    Map<String, Object> data = pending.get(i) == null
                            ? Map.of("count", 0, "rows", List.of()) : pending.get(i).get().data();
                    results.put(f.id(), data);
                    scope.put(f.id(), data);
                    order.add(f.id());
                } catch (ActivityFailure e) {
                    status = "Failed";
                    throw ApplicationFailure.newNonRetryableFailure(
                            "Fragment '" + f.id() + "' (" + f.domain() + ") failed: " + reasonOf(e), "IntentFragmentFailed");
                }
            }
        }
        status = "Completed";
        return new OpenIntent.Result("Completed", List.copyOf(order), results);
    }

    @Override
    public String status() { return status; }

    private static Map<String, String> registeredDomains() {
        if (Workflow.getVersion("recorded-domain-registry-v1", Workflow.DEFAULT_VERSION, 1) == Workflow.DEFAULT_VERSION)
            return LEGACY_QUEUES;
        return Workflow.newLocalActivityStub(DomainRegistryActivities.class, LocalActivityOptions.newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(10)).build()).domains().queues();
    }

    private OpenIntentActivities stub(String domain) {
        return stubs.computeIfAbsent(domain, d -> Workflow.newActivityStub(OpenIntentActivities.class,
                ActivityOptions.newBuilder().setTaskQueue(domainQueues.get(d))
                        .setStartToCloseTimeout(Duration.ofSeconds(30))
                        .setRetryOptions(RetryOptions.newBuilder()
                                .setInitialInterval(Duration.ofSeconds(1)).setBackoffCoefficient(2.0)
                                .setMaximumInterval(Duration.ofSeconds(30)).setMaximumAttempts(5)
                                .setDoNotRetry("Unauthorized", "OperationRejected", "OperationNotRegistered", "IntentRejected")
                                .build())
                        .build()));
    }

    private static String reasonOf(ActivityFailure e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        var msg = t instanceof ApplicationFailure af ? af.getOriginalMessage() : t.getMessage();
        msg = msg == null ? e.getMessage() : msg;
        return msg.length() > 500 ? msg.substring(0, 500) : msg;
    }
}
