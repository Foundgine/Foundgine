package com.foundgine.federation.mutation;

import java.util.Map;

/** Runs a planned mutation durably. The Temporal implementation is in the stitching service. */
public interface MutationRunner {
    /** A second start of the same (tenant, mutationId) does not run again. False when it was started with other content. */
    boolean start(String tenant, MutationPlanner.Prepared prepared);

    /** {@code {status: RUNNING}} or the saga result; null when this tenant has no such mutation. */
    Map<String, Object> status(String tenant, String mutationId);
}
