using System.Text.Json;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Federation;
using Foundgine.Workflow;

namespace Foundgine.Federation.Temporal;

public sealed record FederatedIntentSubmissionResult(
    string Status,
    string Message,
    FederatedPlan Plan,
    FoundgineWorkflowStartResult? Workflow = null);

/// <summary>
/// Server-side bridge from the YAML federation planner to Temporal. It discovers live domain fingerprints,
/// plans the natural-language intent against the federation definition, preflights caller claims, then maps
/// the direct domain-capability plan into the shared Temporal plan contract. The target is a federation entry (or a
/// single workflow): an entry plans every route and starts the least busy workflow able to process the intent, then
/// the shallowest plan, then the first registered.
/// </summary>
public sealed class FederatedIntentSubmissionService(
    FederationDefinition federation,
    string target,
    FederationDomainEndpointCatalog endpoints,
    ICallerClaimsResolver callerClaimsResolver,
    IFoundgineWorkflowStarter starter,
    IWorkflowLoadProbe load)
{
    public async Task<FederatedIntentSubmissionResult> SubmitAsync(
        string tenantId,
        string initiator,
        string businessKey,
        string intent,
        string payloadJson,
        string? callerBearerToken,
        string? correlationId = null,
        Guid? sourceMessageId = null,
        CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(tenantId);
        ArgumentException.ThrowIfNullOrWhiteSpace(initiator);
        ArgumentException.ThrowIfNullOrWhiteSpace(businessKey);
        ArgumentException.ThrowIfNullOrWhiteSpace(intent);
        ArgumentNullException.ThrowIfNull(payloadJson);
        using (JsonDocument.Parse(payloadJson)) { }
        var requestPayload = JsonSerializer.Deserialize<FederatedIntentRequest>(payloadJson,
            new JsonSerializerOptions(JsonSerializerDefaults.Web));
        if (requestPayload is null || !DateOnly.TryParseExact(requestPayload.AsOf, "yyyy-MM-dd",
                System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.None, out _))
            throw new ArgumentException("The workflow payload must contain an ISO 'asOf' date in yyyy-MM-dd format.", nameof(payloadJson));

        var entry = federation.Entry(target);
        var routed = (entry is null ? new[] { target } : entry.Routes.ToArray())
            .Select(name => federation.Workflow(name) ?? throw new InvalidOperationException($"Federation target '{target}' references unknown workflow '{name}'."))
            .ToArray();

        var available = new HashSet<string>(StringComparer.Ordinal);
        foreach (var domainName in routed.SelectMany(candidate => candidate.Domains).Distinct(StringComparer.Ordinal))
        {
            cancellationToken.ThrowIfCancellationRequested();
            var expected = federation.Domain(domainName)
                ?? throw new InvalidOperationException($"Federation target '{target}' references unknown domain '{domainName}'.");
            try
            {
                var metadata = endpoints.GetRequired(domainName).Metadata();
                if (string.Equals(metadata.Domain, expected.Name, StringComparison.OrdinalIgnoreCase) &&
                    string.Equals(metadata.Version, expected.Version, StringComparison.Ordinal) &&
                    string.Equals(metadata.Fingerprint, expected.Fingerprint, StringComparison.OrdinalIgnoreCase))
                    available.Add(domainName);
            }
            catch (HttpRequestException) { }
            catch (InvalidOperationException) { }
            catch (TaskCanceledException) when (!cancellationToken.IsCancellationRequested) { }
        }

        FederatedPlan plan;
        Foundgine.Runtime.Configuration.FoundgineYamlFederatedWorkflow workflow;
        if (entry is null)
        {
            workflow = routed[0];
            plan = FederatedPlanner.Plan(federation, workflow, intent, available);
        }
        else
        {
            // Availability is read before routing; an unreadable load counts as unknown and never wins on load alone.
            var loads = new Dictionary<string, int?>(StringComparer.Ordinal);
            if (routed.Length > 1)
                foreach (var candidate in routed)
                    loads[candidate.Name] = await FederatedLoad.TryReadAsync(load, tenantId, candidate.Name, cancellationToken).ConfigureAwait(false);
            var decision = FederatedRouter.Route(federation, entry, intent, available, name => loads.GetValueOrDefault(name));
            if (!decision.Routed)
                return new FederatedIntentSubmissionResult(decision.Status, decision.Message, decision.Plan!);
            workflow = federation.Workflow(decision.Workflow!)!;
            plan = decision.Plan!;
        }
        if (!plan.Planned)
            return new FederatedIntentSubmissionResult(plan.Status, plan.Message, plan);
        if (plan.Records)
            return new FederatedIntentSubmissionResult("UNSUPPORTED", "Record listings are not supported by durable execution.", plan);

        // Checked first: a summary would otherwise run as a plain intersection and drop customers with none.
        if (plan.Summary is not null)
            return new FederatedIntentSubmissionResult("UNSUPPORTED", "Counts and averages are not supported by durable execution.", plan);

        // The durable workflow only intersects identities; it does not read counts or amounts.
        if (plan.Threshold is not null)
            return new FederatedIntentSubmissionResult("UNSUPPORTED", "Count and amount conditions are not supported by durable execution.", plan);

        // The durable workflow intersects its steps, so it must not run a request that asks for alternatives.
        if (plan.Any || plan.Steps.Any(step => step.Alternative))
            return new FederatedIntentSubmissionResult("UNSUPPORTED", "Alternatives ('or') are not supported by durable execution.", plan);

        // Intersecting an excluded step would return exactly the subjects the request rules out.
        if (plan.Steps.Any(step => step.Excluded))
            return new FederatedIntentSubmissionResult("UNSUPPORTED", "Exclusions ('without', 'no') are not supported by durable execution.", plan);

        // Durable execution does not pass through the orchestrator, so the tenant list is applied here too.
        if (!federation.AdmitsTenant(tenantId))
            return new FederatedIntentSubmissionResult("DENIED", "The caller's tenant is not recognised.", plan);

        var callerClaims = callerClaimsResolver.ResolveClaims(callerBearerToken);
        var denied = plan.Steps.Where(step => !step.RequiredClaims.All(callerClaims.Contains))
            .Select(step => step.Domain + "." + step.Capability).ToArray();
        if (denied.Length > 0)
            return new FederatedIntentSubmissionResult("DENIED",
                $"The caller is not authorized for: {string.Join(", ", denied)}.", plan);
        if (plan.Steps.Count > workflow.MaxSteps)
            throw new InvalidOperationException($"The grounded intent has {plan.Steps.Count} steps; workflow '{workflow.Name}' allows {workflow.MaxSteps}.");

        var metadataSnapshots = plan.Steps.Select(step => step.Domain).Distinct(StringComparer.OrdinalIgnoreCase)
            .Select(domainName =>
            {
                var domain = federation.Domain(domainName)!;
                return new WorkflowIntentComposer.MetadataSnapshot(domain.Name, domain.Version, domain.Fingerprint);
            }).ToArray();
        var steps = plan.Steps.Select(step => new WorkflowIntentComposer.Step(
            step.Id,
            step.Domain,
            "subworkflow",
            step.Capability,
            step.Version,
            step.Capability,
            step.DependsOn,
            [$"{step.Domain}.{step.Capability}"],
            step.RequiredClaims,
            null,
            null,
            step.MetadataFingerprint)).ToArray();
        var temporalPlan = new WorkflowIntentComposer.Plan(plan.IntentFingerprint, metadataSnapshots, steps);

        var started = await starter.StartFederatedAsync(new FoundgineFederatedWorkflowStartRequest(
            tenantId, initiator, workflow.Name, businessKey, payloadJson, temporalPlan,
            correlationId, sourceMessageId), cancellationToken).ConfigureAwait(false);
        return new FederatedIntentSubmissionResult("STARTED", plan.Message, plan, started);
    }
}
