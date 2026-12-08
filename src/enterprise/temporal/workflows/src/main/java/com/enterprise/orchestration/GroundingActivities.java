package com.enterprise.orchestration;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

@ActivityInterface
public interface GroundingActivities {
    @ActivityMethod(name = "foundgine.intent.ground")
    GroundedIntent.GroundingSnapshot ground(GroundedIntent.GroundingRequest request);
}
