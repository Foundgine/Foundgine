package com.enterprise.erp.integration;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;
import java.util.Map;

/**
 * ERP side of the open-intent stitch (contracts/schemas/open-intent-fragment.v1.json). The orchestration workflow sends a
 * semantic read fragment; the ERP resolves and authorizes it itself. Names and shapes are the cross-language contract.
 * Non-retryable failure types: "IntentRejected" (malformed or unknown entity/field) and "Unauthorized".
 */
@ActivityInterface
public interface OpenIntentActivities {
    String READ = "foundgine.intent.read";

    @ActivityMethod(name = READ)
    FragmentResult read(FragmentRequest request);

    record FragmentRequest(int schemaVersion, String tenantId, String correlationId, String fragmentId,
                           Map<String, Object> intent) {}

    /** data = {"count": n, "rows": [ {field: value, ...} ]}; values are JSON scalars. */
    record FragmentResult(Map<String, Object> data) {}

    /** Convenience for the reader's output shape. */
    static FragmentResult rows(List<Map<String, Object>> rows) {
        return new FragmentResult(Map.of("count", rows.size(), "rows", rows));
    }
}
