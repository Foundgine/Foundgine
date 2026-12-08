package com.enterprise.orchestration;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;

/** CRM-owned candidate discovery. The orchestration workflow never calls CRM directly. */
@ActivityInterface
public interface CustomerResolutionActivities {
    @ActivityMethod(name = "foundgine.intent.customer-candidates")
    List<GroundedIntent.CustomerCandidate> search(GroundedIntent.CustomerCandidateRequest request);
}
