package com.enterprise.orchestration;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

/**
 * Client-side view of the generic domain read activity. ERP and CRM each register an implementation on their own task
 * queue under the same name; the domain resolves the fragment against its semantic model and runs it through its own
 * authorization. Failure types the workflow does not retry: Unauthorized, OperationRejected, OperationNotRegistered.
 */
@ActivityInterface
public interface OpenIntentActivities {
    @ActivityMethod(name = OpenIntent.READ_ACTIVITY)
    OpenIntent.FragmentResult read(OpenIntent.FragmentRequest request);
}
