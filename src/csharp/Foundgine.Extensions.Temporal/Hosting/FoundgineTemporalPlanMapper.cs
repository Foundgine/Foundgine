using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Workflow;
using Foundgine.Runtime.Configuration;

namespace Foundgine.Extensions.Temporal.Hosting;

/// <summary>Host-owned mapping from a grounded semantic subworkflow to a registered Temporal operation.</summary>
public interface IFoundgineTemporalPlanBindingResolver
{
    FoundgineTemporalOperationBinding Resolve(WorkflowIntentComposer.Step step);
}

/// <summary>Explicit execution binding. No operation or integration name is inferred from semantic metadata.</summary>
public sealed record FoundgineTemporalOperationBinding(
    string Operation,
    string? CompensationOperation = null,
    bool RequiresApproval = false,
    TimeSpan? ApprovalTimeout = null,
    string? Integration = null,
    bool AllowInitiatorApproval = false);

/// <summary>Compiles a validated, grounded intent plan into the existing generic Temporal process contract.</summary>
public static class FoundgineTemporalPlanMapper
{
    /// <summary>Maps a grounded plan together with its compiled application-owned federation workflow declaration.</summary>
    public static FoundgineProcessDefinition Map(
        string processName,
        WorkflowIntentComposer.Plan plan,
        FoundgineYamlFederatedWorkflow workflow,
        IFoundgineTemporalPlanBindingResolver resolver)
    {
        ArgumentNullException.ThrowIfNull(plan);
        ArgumentNullException.ThrowIfNull(workflow);
        if (!string.Equals(processName, workflow.Name, StringComparison.Ordinal))
            throw new ArgumentException("The Temporal process name must match the compiled federation workflow name.", nameof(processName));
        if (workflow.MaxSteps is < 1 or > 64 || plan.Steps is null || plan.Steps.Count is < 1 || plan.Steps.Count > workflow.MaxSteps)
            throw new ArgumentException("The grounded plan exceeds the workflow's declared step limit.", nameof(plan));
        var identityAnchors = workflow.IdentityAnchors
            ?? throw new ArgumentException("The compiled federation workflow has no identity anchors.", nameof(workflow));
        if (string.IsNullOrWhiteSpace(workflow.Name) || string.IsNullOrWhiteSpace(workflow.Version) ||
            string.IsNullOrWhiteSpace(workflow.SubjectIdentity) || string.IsNullOrWhiteSpace(workflow.SubjectDomain) ||
            string.IsNullOrWhiteSpace(workflow.SubjectCapability) || string.IsNullOrWhiteSpace(workflow.OutputEntity) ||
            workflow.Domains is null || workflow.OutputFields is null || workflow.OutputFields.Count == 0 ||
            identityAnchors.Count < 2)
            throw new ArgumentException("The compiled federation workflow declaration or its identity anchors are incomplete.", nameof(workflow));
        if (identityAnchors.Count != workflow.Domains.Count ||
            identityAnchors.Select(x => x.Domain).Distinct(StringComparer.OrdinalIgnoreCase).Count() != identityAnchors.Count ||
            workflow.Domains.Any(domain => !identityAnchors.Any(anchor =>
                string.Equals(anchor.Domain, domain, StringComparison.OrdinalIgnoreCase))))
            throw new ArgumentException("The federation workflow must declare exactly one identity anchor for each participating domain.", nameof(workflow));
        if (workflow.Domains.Distinct(StringComparer.OrdinalIgnoreCase).Count() != workflow.Domains.Count)
            throw new ArgumentException("The workflow contains duplicate participating domains.", nameof(workflow));
        if (!workflow.Domains.Contains(workflow.SubjectDomain, StringComparer.OrdinalIgnoreCase))
            throw new ArgumentException("The workflow subject domain must be one of its participating domains.", nameof(workflow));
        if (workflow.OutputFields.Select(field => field.Name).Distinct(StringComparer.Ordinal).Count() != workflow.OutputFields.Count)
            throw new ArgumentException("Federated workflow output field names must be unique.", nameof(workflow));
        var allowed = workflow.Domains.ToHashSet(StringComparer.OrdinalIgnoreCase);
        var outside = plan.Steps.FirstOrDefault(step => !allowed.Contains(step.Domain));
        if (outside is not null)
            throw new ArgumentException($"Grounded step '{outside.Id}' uses undeclared domain '{outside.Domain}'.", nameof(plan));

        var definition = Map(processName, plan, resolver);
        if (definition.Steps.Any(step => string.Equals(step.Name, workflow.OutputEntity, StringComparison.Ordinal)))
            throw new ArgumentException("A grounded step name cannot collide with the federated output entity name.", nameof(plan));
        return definition with
        {
            Federation = new FoundgineFederatedWorkflowContext(workflow.Name, workflow.Version,
                workflow.IntentName, workflow.IntentDescription, workflow.SubjectIdentity, workflow.SubjectDomain,
                workflow.SubjectCapability, workflow.Domains.ToArray(), workflow.ExecutionMode, workflow.Combine,
                workflow.MaxSteps, workflow.OutputEntity,
                workflow.OutputFields.Select(field => new FoundgineFederatedOutputField(field.Name, field.From)).ToArray(),
                identityAnchors.Select(anchor => new FoundgineFederatedIdentityAnchor(
                    anchor.Domain, anchor.Model, anchor.Version, anchor.Property)).ToArray())
        };
    }

    public static FoundgineProcessDefinition Map(
        string processName,
        WorkflowIntentComposer.Plan plan,
        IFoundgineTemporalPlanBindingResolver resolver)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(processName);
        ArgumentNullException.ThrowIfNull(plan);
        ArgumentNullException.ThrowIfNull(resolver);
        if (plan.Steps is null || plan.Steps.Count is < 1 or > WorkflowIntentComposer.MaxRequirements)
            throw new ArgumentException("A grounded Temporal plan must contain 1 to 32 steps.", nameof(plan));

        var snapshots = plan.Metadata
            ?? throw new ArgumentException("The grounded plan must carry domain metadata snapshots.", nameof(plan));
        var metadata = snapshots.ToDictionary(x => x.Domain, StringComparer.OrdinalIgnoreCase);
        if (metadata.Count != snapshots.Count)
            throw new ArgumentException("The grounded plan contains duplicate domain metadata snapshots.", nameof(plan));

        var seen = new HashSet<string>(StringComparer.Ordinal);
        var steps = new List<FoundgineProcessStep>(plan.Steps.Count);
        foreach (var step in plan.Steps)
        {
            if (step is null || string.IsNullOrWhiteSpace(step.Id) || !seen.Add(step.Id))
                throw new ArgumentException("Grounded step IDs must be non-empty and unique.", nameof(plan));
            if (!string.Equals(step.Kind, "subworkflow", StringComparison.Ordinal))
                throw new ArgumentException($"Grounded step '{step.Id}' is not an executable subworkflow.", nameof(plan));
            if (!metadata.TryGetValue(step.Domain, out var snapshot) ||
                !string.Equals(snapshot.Fingerprint, step.MetadataFingerprint, StringComparison.Ordinal))
                throw new ArgumentException($"Grounded step '{step.Id}' does not match its pinned domain metadata.", nameof(plan));
            if (step.DependsOn is null || step.DependsOn.Any(dependency => !seen.Contains(dependency)) ||
                step.DependsOn.Distinct(StringComparer.Ordinal).Count() != step.DependsOn.Count)
                throw new ArgumentException($"Grounded step '{step.Id}' has an unknown, forward, or duplicate dependency.", nameof(plan));

            var binding = resolver.Resolve(step) ?? throw new ArgumentException(
                $"No host execution binding exists for grounded subworkflow '{step.Domain}/{step.Capability}@{step.Version}'.", nameof(resolver));
            if (string.IsNullOrWhiteSpace(binding.Operation))
                throw new ArgumentException($"The execution binding for '{step.Id}' has no registered operation name.", nameof(resolver));
            if (binding.RequiresApproval && binding.ApprovalTimeout is { } timeout && timeout <= TimeSpan.Zero)
                throw new ArgumentException($"The approval timeout for '{step.Id}' must be positive.", nameof(resolver));

            steps.Add(new FoundgineProcessStep(step.Id, binding.Operation, binding.CompensationOperation,
                binding.RequiresApproval, binding.ApprovalTimeout, binding.Integration,
                new FoundgineGroundedStepContext(step.Domain, step.Kind, step.Capability, step.Version,
                    step.BusinessService, step.DependsOn.ToArray(), step.Capabilities.ToArray(),
                    step.RequiredClaims.ToArray(), step.MetadataFingerprint),
                binding.AllowInitiatorApproval));
        }

        return new FoundgineProcessDefinition(processName, steps,
            snapshots.Select(x => new FoundgineDomainMetadataStatus(x.Domain, x.MetadataVersion, x.Fingerprint)).ToArray());
    }
}
