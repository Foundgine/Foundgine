using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Workflow;

namespace Foundgine.Extensions.Temporal.Hosting;

public sealed record FoundgineWorkflowIntentPlan(string Process, WorkflowIntentComposer.Plan Plan);

/// <summary>
/// Application-owned: grounds an open intent into a plan for a registered federated workflow. A plan never carries
/// operation names, so a caller can only reach operations the host has bound.
/// </summary>
public interface IFoundgineWorkflowIntentPlanner
{
    /// <summary>Returns <see langword="null"/> when the intent is refused or cannot be grounded.</summary>
    Task<FoundgineWorkflowIntentPlan?> PlanAsync(
        string intent, SecurityExecutionContext caller, CancellationToken cancellationToken = default);
}
