package com.enterprise.orchestration;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.Map;

/**
 * Reads the composition's domain registry. Run as a local activity so the registry a stitch used is recorded in its
 * history: replay never depends on the registry a later worker carries.
 */
@ActivityInterface
public interface DomainRegistryActivities {
    /** @param queues registered domain -> task queue. */
    record DomainRegistry(Map<String, String> queues) {}

    @ActivityMethod(name = "foundgine.domains.list")
    DomainRegistry domains();
}
