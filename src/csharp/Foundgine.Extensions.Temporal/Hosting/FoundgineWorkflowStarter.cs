using System.Text.RegularExpressions;
using Foundgine.Extensions.Temporal.Configuration;
using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Observability;
using Foundgine.Extensions.Temporal.Workflows;
using Foundgine.Runtime.Configuration;
using Foundgine.Workflow;
using Temporalio.Api.Enums.V1;
using Temporalio.Client;
using Temporalio.Exceptions;

namespace Foundgine.Extensions.Temporal.Hosting;

/// <summary>Server-side catalog of processes. Clients pick a name; only the host defines what runs.</summary>
public sealed class FoundgineProcessCatalog
{
    private readonly Dictionary<string, FoundgineProcessDefinition> _definitions = new(StringComparer.Ordinal);
    private readonly Dictionary<string, FoundgineFederatedWorkflowRegistration> _federated = new(StringComparer.Ordinal);

    public FoundgineProcessCatalog Add(FoundgineProcessDefinition definition)
    {
        ArgumentNullException.ThrowIfNull(definition);
        if (definition.Steps.Count == 0) throw new ArgumentException("A process needs at least one step.", nameof(definition));
        if (definition.Steps.Select(s => s.Name).Distinct(StringComparer.Ordinal).Count() != definition.Steps.Count)
            throw new ArgumentException("Step names must be unique within a process.", nameof(definition));
        if (_federated.ContainsKey(definition.Name))
            throw new ArgumentException($"Process '{definition.Name}' is already registered as a federated workflow.", nameof(definition));
        if (!_definitions.TryAdd(definition.Name, definition))
            throw new ArgumentException($"Process '{definition.Name}' is already registered.", nameof(definition));
        return this;
    }

    /// <summary>Registers a compiled YAML workflow and host-owned operation bindings for derived grounded plans.</summary>
    public FoundgineProcessCatalog AddFederatedWorkflow(
        FoundgineYamlFederatedWorkflow workflow, IFoundgineTemporalPlanBindingResolver bindingResolver)
    {
        ArgumentNullException.ThrowIfNull(workflow);
        ArgumentNullException.ThrowIfNull(bindingResolver);
        var identityAnchors = workflow.IdentityAnchors;
        if (string.IsNullOrWhiteSpace(workflow.Name) || string.IsNullOrWhiteSpace(workflow.Version) ||
            workflow.MaxSteps is < 1 or > 64 || workflow.Domains is null || workflow.Domains.Count < 2 ||
            workflow.OutputFields is null || workflow.OutputFields.Count == 0 ||
            identityAnchors is null || identityAnchors.Count < 2 ||
            identityAnchors.Count != workflow.Domains.Count ||
            identityAnchors.Select(x => x.Domain).Distinct(StringComparer.OrdinalIgnoreCase).Count() != identityAnchors.Count ||
            workflow.Domains.Any(domain => !identityAnchors.Any(anchor =>
                string.Equals(anchor.Domain, domain, StringComparison.OrdinalIgnoreCase))) ||
            !workflow.Domains.Contains(workflow.SubjectDomain, StringComparer.OrdinalIgnoreCase))
            throw new ArgumentException("The compiled federated workflow declaration or its identity anchors are incomplete.", nameof(workflow));
        if (_definitions.ContainsKey(workflow.Name) || !_federated.TryAdd(workflow.Name,
                new FoundgineFederatedWorkflowRegistration(workflow, bindingResolver)))
            throw new ArgumentException($"Process '{workflow.Name}' is already registered.", nameof(workflow));
        return this;
    }

    public bool TryGet(string name, out FoundgineProcessDefinition definition) =>
        _definitions.TryGetValue(name, out definition!);

    public bool TryGetFederated(string name, out FoundgineFederatedWorkflowRegistration registration) =>
        _federated.TryGetValue(name, out registration!);

    public IReadOnlyCollection<string> Names => _definitions.Keys.Concat(_federated.Keys).ToArray();
}

/// <summary>Trusted server-side registration; operation bindings never come from an intent or workflow payload.</summary>
public sealed record FoundgineFederatedWorkflowRegistration(
    FoundgineYamlFederatedWorkflow Workflow, IFoundgineTemporalPlanBindingResolver BindingResolver);


/// <summary>Host-owned domain API registration. Endpoint addresses are never accepted from an intent request.</summary>
public sealed record FoundgineDomainApiRegistration(string Domain, Uri BaseAddress);

/// <summary>Configured domain APIs used by the Temporal discovery activity.</summary>
public sealed class FoundgineDomainMetadataCatalog
{
    private readonly Dictionary<string, FoundgineDomainApiRegistration> _domains = new(StringComparer.OrdinalIgnoreCase);

    public FoundgineDomainMetadataCatalog Add(string domain, Uri baseAddress)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(domain);
        ArgumentNullException.ThrowIfNull(baseAddress);
        if (!baseAddress.IsAbsoluteUri || (baseAddress.Scheme != Uri.UriSchemeHttps && baseAddress.Scheme != Uri.UriSchemeHttp) ||
            !string.IsNullOrEmpty(baseAddress.UserInfo))
            throw new ArgumentException("Domain API base address must be an absolute HTTP(S) URI without embedded credentials.", nameof(baseAddress));
        if (!_domains.TryAdd(domain, new FoundgineDomainApiRegistration(domain, baseAddress)))
            throw new ArgumentException($"Domain API '{domain}' is already registered.", nameof(domain));
        return this;
    }

    public IReadOnlyList<FoundgineDomainApiRegistration> Registrations =>
        _domains.Values.OrderBy(x => x.Domain, StringComparer.Ordinal).ToArray();
}

public sealed record FoundgineWorkflowStartRequest(
    string TenantId,
    string Initiator,
    string Process,
    string BusinessKey,
    string PayloadJson,
    string? CorrelationId = null,
    Guid? SourceMessageId = null);

public sealed record FoundgineFederatedWorkflowStartRequest(
    string TenantId,
    string Initiator,
    string Process,
    string BusinessKey,
    string PayloadJson,
    WorkflowIntentComposer.Plan GroundedPlan,
    string? CorrelationId = null,
    Guid? SourceMessageId = null);

public sealed record FoundgineWorkflowStartResult(string WorkflowId, bool AlreadyExisted);

public interface IFoundgineWorkflowStarter
{
    Task<FoundgineWorkflowStartResult> StartAsync(FoundgineWorkflowStartRequest request, CancellationToken cancellationToken = default);
    Task<FoundgineWorkflowStartResult> StartFederatedAsync(FoundgineFederatedWorkflowStartRequest request, CancellationToken cancellationToken = default);
    string WorkflowId(string tenantId, string process, string businessKey);
}

public sealed partial class FoundgineWorkflowStarter(
    ITemporalClient client, FoundgineProcessCatalog catalog, FoundgineTemporalOptions options) : IFoundgineWorkflowStarter
{
    [GeneratedRegex(@"^[A-Za-z0-9._:\-]{1,128}$")]
    private static partial Regex SafeSegment();

    /// <summary>
    /// Deterministic id: the same tenant/process/business key always maps to the same workflow, which is what makes
    /// at-least-once outbox delivery and HTTP retries idempotent. Segments are validated so ids cannot cross tenants.
    /// </summary>
    public string WorkflowId(string tenantId, string process, string businessKey)
    {
        foreach (var (name, value) in new[] { ("tenant", tenantId), ("process", process), ("businessKey", businessKey) })
            if (!SafeSegment().IsMatch(value))
                throw new ArgumentException($"Invalid {name}: 1–128 chars of letters, digits, '.', '_', ':' or '-'.");
        return $"{options.WorkflowIdPrefix}/{tenantId}/{process}/{businessKey}";
    }

    public Task<FoundgineWorkflowStartResult> StartAsync(
        FoundgineWorkflowStartRequest request, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (!catalog.TryGet(request.Process, out var definition))
            throw new ArgumentException($"Unknown process '{request.Process}'.", nameof(request));
        return StartDefinitionAsync(request.TenantId, request.Initiator, request.Process, request.BusinessKey,
            request.PayloadJson, definition, request.CorrelationId, request.SourceMessageId, cancellationToken);
    }

    /// <summary>
    /// Starts a workflow from a validated, metadata-grounded plan. The workflow declaration and operation resolver
    /// are registered by the host; only the grounded plan is supplied at invocation time.
    /// </summary>
    public Task<FoundgineWorkflowStartResult> StartFederatedAsync(
        FoundgineFederatedWorkflowStartRequest request, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (!catalog.TryGetFederated(request.Process, out var registration))
            throw new ArgumentException($"Unknown federated workflow '{request.Process}'.", nameof(request));
        if (!string.Equals(registration.Workflow.Name, request.Process, StringComparison.Ordinal))
            throw new InvalidOperationException("The registered federation workflow name does not match the requested process.");

        var definition = FoundgineTemporalPlanMapper.Map(request.Process, request.GroundedPlan,
            registration.Workflow, registration.BindingResolver);
        return StartDefinitionAsync(request.TenantId, request.Initiator, request.Process, request.BusinessKey,
            request.PayloadJson, definition, request.CorrelationId, request.SourceMessageId, cancellationToken);
    }

    private async Task<FoundgineWorkflowStartResult> StartDefinitionAsync(
        string tenantId, string initiator, string process, string businessKey, string payloadJson,
        FoundgineProcessDefinition definition, string? correlationId, Guid? sourceMessageId,
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var id = WorkflowId(tenantId, process, businessKey);
        var input = new FoundgineProcessInput(tenantId, initiator, businessKey, payloadJson, definition,
            options.ToActivityPolicy(), correlationId, sourceMessageId, options.IntentHooks);

        try
        {
            await client.StartWorkflowAsync(
                (FoundgineProcessWorkflow wf) => wf.RunAsync(input),
                new WorkflowOptions(id, options.TaskQueue)
                {
                    IdConflictPolicy = WorkflowIdConflictPolicy.UseExisting,
                    IdReusePolicy = WorkflowIdReusePolicy.AllowDuplicateFailedOnly
                }).ConfigureAwait(false);
            FoundgineTemporalDiagnostics.RecordStart(process, "started");
            return new(id, false);
        }
        catch (WorkflowAlreadyStartedException)
        {
            FoundgineTemporalDiagnostics.RecordStart(process, "duplicate");
            return new(id, true);
        }
    }
}
