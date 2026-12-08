package com.enterprise.orchestration;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

/** Run as a local activity, so the composed plan is recorded and replay never depends on a later vocabulary. */
@ActivityInterface
public interface ComposeActivities {
    @ActivityMethod(name = "foundgine.intent.compose")
    InboundIntent.Composition compose(InboundIntent.Request request);
}
