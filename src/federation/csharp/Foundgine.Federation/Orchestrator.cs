namespace Foundgine.Federation;

public sealed record OutcomeRow(IReadOnlyList<KeyValuePair<string, object?>> Fields)
{
    public object? Get(string name) => Fields.FirstOrDefault(f => f.Key == name).Value;
}

public sealed record FederationOutcome(string Status, string Message, FederatedPlan? Plan, IReadOnlyList<OutcomeRow> Rows, IReadOnlyList<string> Diagnostics)
{
    public IReadOnlyList<string> Domains =>
        Plan is null ? [] : Plan.Steps.Select(s => s.Domain).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();
}

/// <summary>
/// Unified intent orchestrator: discovers available domains (pinned fingerprints), plans, pre-checks authorization
/// for every step before any domain is called, executes the steps through each domain's own boundary, and composes
/// the result on the shared identity. Mirrors the Java <c>Orchestrator</c> class.
/// </summary>
public sealed class Orchestrator
{
    private readonly FederationDefinition federation;
    private readonly IReadOnlyDictionary<string, IDomainEndpoint> endpoints;
    private readonly ICallerClaimsResolver callerClaimsResolver;

    public Orchestrator(FederationDefinition federation, IEnumerable<IDomainEndpoint> endpointList, ICallerClaimsResolver? callerClaimsResolver = null)
    {
        this.federation = federation;
        endpoints = DomainEndpoints.ByDomain(endpointList);
        this.callerClaimsResolver = callerClaimsResolver ?? DomainEndpoints.ForDevelopmentCallers(federation);
    }

    /// <summary>Discovery: a domain is available only if it answers and its live fingerprint equals the pinned definition.</summary>
    public HashSet<string> Discover(List<string> diagnostics)
    {
        var available = new HashSet<string>(StringComparer.Ordinal);
        foreach (var d in federation.Domains)
        {
            if (!endpoints.TryGetValue(d.Name, out var endpoint)) { diagnostics.Add(d.Name + ": no endpoint"); continue; }
            try
            {
                var metadata = endpoint.Metadata();
                if (!string.Equals(metadata.Domain, d.Name, StringComparison.Ordinal))
                    diagnostics.Add(d.Name + ": metadata domain identity mismatch");
                else if (!string.Equals(metadata.Version, d.Version, StringComparison.Ordinal))
                    diagnostics.Add(d.Name + ": metadata version mismatch");
                else if (string.Equals(d.Fingerprint, metadata.Fingerprint, StringComparison.OrdinalIgnoreCase))
                    available.Add(d.Name);
                else diagnostics.Add(d.Name + ": metadata fingerprint mismatch");
            }
            catch (Exception e)
            {
                diagnostics.Add($"{d.Name}: unavailable ({e.Message})");
            }
        }
        return available;
    }

    /// <summary>Tasks each workflow is processing in this process; the router reads it to pick the least busy route.</summary>
    public InFlightLoad Load { get; } = new();

    /// <summary>Asks a workflow by name, or an entry by name: the entry plans every route and runs the least busy one able to process the intent.</summary>
    public FederationOutcome Ask(string name, string intent, string? bearerToken, string asOf)
    {
        var diagnostics = new List<string>();
        if (federation.Entry(name) is { } entry)
        {
            var decision = FederatedRouter.Route(federation, entry, intent, Discover(diagnostics), workflowName => Load.Running(workflowName));
            if (!decision.Routed) return new FederationOutcome(decision.Status, decision.Message, decision.Plan, [], diagnostics);
            return Execute(federation.Workflow(decision.Workflow!)!, decision.Plan!, bearerToken, asOf, diagnostics);
        }
        var workflow = federation.Workflow(name) ?? throw new ArgumentException("Unknown workflow " + name);
        var plan = FederatedPlanner.Plan(federation, workflow, intent, Discover(diagnostics));
        if (!plan.Planned) return new FederationOutcome(plan.Status, plan.Message, plan, [], diagnostics);
        return Execute(workflow, plan, bearerToken, asOf, diagnostics);
    }

    private FederationOutcome Execute(Foundgine.Runtime.Configuration.FoundgineYamlFederatedWorkflow workflow, FederatedPlan plan,
        string? bearerToken, string asOf, List<string> diagnostics)
    {
        using var counted = Load.Begin(workflow.Name);

        // Fail closed before any domain call: the caller's trusted claims must cover every planned step.
        var claims = callerClaimsResolver.ResolveClaims(bearerToken);
        var denied = plan.Steps.Where(s => !s.RequiredClaims.All(claims.Contains)).Select(s => s.Domain + "." + s.Capability).ToArray();
        if (denied.Length > 0)
            return new FederationOutcome("DENIED", $"The caller is not authorized for: {string.Join(", ", denied)}.", plan, [], diagnostics);

        var values = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal); // identity -> "domain.capability.measure" -> value
        IReadOnlyList<string>? universe = null;
        var matched = new List<HashSet<string>>();
        try
        {
            foreach (var step in plan.Steps)
            {
                var response = endpoints[step.Domain].Execute(step.Capability, universe, asOf, bearerToken);
                if (!string.Equals(response.Domain, step.Domain, StringComparison.Ordinal) ||
                    !string.Equals(response.Capability, step.Capability, StringComparison.Ordinal) ||
                    !string.Equals(response.Fingerprint, step.MetadataFingerprint, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException(step.Domain + " answered with a domain, capability or metadata fingerprint different from the plan pinned");
                var ids = new List<string>();
                foreach (var row in response.Rows)
                {
                    if (!ids.Contains(row.Identity)) ids.Add(row.Identity);
                    if (!values.TryGetValue(row.Identity, out var target)) values[row.Identity] = target = new Dictionary<string, object?>(StringComparer.Ordinal);
                    foreach (var (k, v) in row.Values) target[step.Domain + "." + step.Capability + "." + k] = v;
                }
                if (universe is null) universe = ids.ToArray(); else matched.Add(new HashSet<string>(ids, StringComparer.Ordinal));
            }
        }
        catch (DomainAccessDeniedException e)
        {
            return new FederationOutcome("DENIED", e.Message, plan, [], diagnostics);
        }
        var ran = plan.Steps.Select(s => s.Domain + "." + s.Capability).ToHashSet(StringComparer.Ordinal);
        var rows = new List<OutcomeRow>();
        foreach (var identity in universe!.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal))
        {
            if (!matched.All(s => s.Contains(identity))) continue;
            var fields = new List<KeyValuePair<string, object?>>();
            foreach (var field in workflow.OutputFields)
            {
                if (field.From == "identity") { fields.Add(KeyValuePair.Create<string, object?>(field.Name, identity)); continue; }
                var source = field.From[..field.From.LastIndexOf('.')];
                if (ran.Contains(source)) fields.Add(KeyValuePair.Create(field.Name, values[identity].GetValueOrDefault(field.From)));
            }
            rows.Add(new OutcomeRow(fields));
        }
        return new FederationOutcome("COMPLETED", $"{rows.Count} {workflow.OutputEntity} row(s).", plan, rows, diagnostics);
    }
}
