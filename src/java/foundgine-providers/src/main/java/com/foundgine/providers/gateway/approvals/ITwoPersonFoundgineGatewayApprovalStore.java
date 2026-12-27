package com.foundgine.providers.gateway.approvals;

import com.foundgine.runtime.MutationPlanApproval;
import java.time.Instant;
import java.util.Optional;

/** Store contract required for two-person approval. */
public interface ITwoPersonFoundgineGatewayApprovalStore extends IFoundgineGatewayApprovalStore {
    /**
     * Atomically removes and returns an approval only when tenant and expiry match and the approval was created by a
     * subject OTHER than {@code approverSubject}. A refused attempt consumes nothing.
     */
    Optional<MutationPlanApproval> takeByAnother(String handleDigest, String approverSubject, String tenant, Instant now);
}
