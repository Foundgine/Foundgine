package com.foundgine.runtime;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.semantic.SemanticRequest;
import java.util.concurrent.CompletionStage;

/**
 * Export planning and execution. An export needs the explicit "&lt;Entity&gt;.Export" capability and, for a
 * warrant-backed request, an export grant; both are checked when the plan is approved and again when it runs.
 */
public interface IFoundgineExportExecutor {
    PlanApproval approveExportPlan(SemanticRequest request, String approvedBy);

    CompletionStage<ExecutionResult> executeApprovedExportAsync(
            PlanApproval approval, ExecutionContext context, CancellationToken cancellationToken);
}
