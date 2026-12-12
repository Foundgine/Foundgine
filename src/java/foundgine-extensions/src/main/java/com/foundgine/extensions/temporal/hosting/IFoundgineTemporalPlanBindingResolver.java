package com.foundgine.extensions.temporal.hosting;

import com.foundgine.workflow.IntentComposition;

/** Host-owned mapping from a grounded semantic subworkflow to an executable registered operation. */
@FunctionalInterface
public interface IFoundgineTemporalPlanBindingResolver {
    FoundgineTemporalOperationBinding resolve(IntentComposition.Step step);
}
