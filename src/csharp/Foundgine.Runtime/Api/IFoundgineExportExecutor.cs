using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Runtime;

/// <summary>
/// Plans and executes exports: reads that additionally require the explicit "&lt;Entity&gt;.Export" capability on every
/// entity, and, for warrant-backed callers, an "export" grant for it in the warrant.
/// This is the enforcement half of an export boundary. Independent human approval, expiry, revocation, replay
/// protection and evidence belong to the host or to the gateway export approval service.
/// </summary>
public interface IFoundgineExportExecutor
{
    /// <summary>Authorizes an export without executing it and binds the result to the exact plan.</summary>
    PlanApproval ApproveExportPlan(SemanticRequest request, string approvedBy);

    /// <summary>Re-authorizes against current policy and warrant, then executes only if the plan is unchanged.</summary>
    Task<ExecutionResult> ExecuteApprovedExportAsync(
        PlanApproval approval,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default);
}
