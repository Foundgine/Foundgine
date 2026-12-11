package com.foundgine.temporal.worker;

import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessInput;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessResult;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessStatus;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Temporal-facing contract for a Foundgine process. */
@WorkflowInterface
public interface TemporalFoundgineProcessContract {
    @WorkflowMethod
    FoundgineProcessResult run(FoundgineProcessInput input);

    @SignalMethod
    void decide(FoundgineApprovalDecision decision);

    @QueryMethod
    FoundgineProcessStatus status();
}
