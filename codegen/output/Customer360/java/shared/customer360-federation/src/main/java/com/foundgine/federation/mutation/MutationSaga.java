package com.foundgine.federation.mutation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies the steps in order. On the first failure it compensates the failed step (its outcome may be unknown) and every
 * applied one, newest first, and goes on past a compensation that fails so that the result names everything left behind.
 * Pure and deterministic: it runs inside the Temporal workflow and, in tests, directly.
 * Status: COMPLETED, COMPENSATED or COMPENSATION_FAILED. There is no isolation: readers can see steps before they are undone.
 */
public final class MutationSaga {
    private MutationSaga() {}

    public static Map<String, Object> run(StepPort port, String tenant, String mutationId, String mutation, List<Step> steps) {
        var report = new ArrayList<Map<String, Object>>();
        for (var step : steps) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("id", step.id());
            entry.put("service", step.service());
            entry.put("model", step.model());
            entry.put("status", "not_run");
            report.add(entry);
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("mutationId", mutationId);
        result.put("mutation", mutation);
        result.put("status", "COMPLETED");
        result.put("steps", report);

        for (int i = 0; i < steps.size(); i++) {
            try {
                report.get(i).put("eventId", port.apply(tenant, mutationId, steps.get(i)));
                report.get(i).put("status", "applied");
            } catch (RuntimeException failure) {
                report.get(i).put("status", "failed");
                report.get(i).put("error", message(failure));
                result.put("failure", steps.get(i).id() + ": " + message(failure));
                result.put("status", "COMPENSATED");
                for (int j = i; j >= 0; j--) compensate(port, tenant, mutationId, steps.get(j), report.get(j), result);
                break;
            }
        }
        return result;
    }

    private static void compensate(StepPort port, String tenant, String mutationId, Step step, Map<String, Object> entry,
                                   Map<String, Object> result) {
        try {
            var removed = port.compensate(tenant, mutationId, step);
            if (removed || entry.get("status").equals("applied")) entry.put("status", "compensated");
        } catch (RuntimeException failure) {
            entry.put("status", "compensation_failed");
            entry.put("error", message(failure));
            result.put("status", "COMPENSATION_FAILED");
        }
    }

    /** The innermost message: Temporal wraps the owner's reason in ActivityFailure. */
    private static String message(Throwable failure) {
        while (failure.getCause() != null && failure.getCause() != failure) failure = failure.getCause();
        return String.valueOf(failure.getMessage());
    }
}
