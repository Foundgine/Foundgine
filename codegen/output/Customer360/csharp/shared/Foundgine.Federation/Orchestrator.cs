namespace Foundgine.Federation;

public sealed record OutcomeRow(IReadOnlyList<KeyValuePair<string, object?>> Fields)
{
    public object? Get(string name) => Fields.FirstOrDefault(f => f.Key == name).Value;
}

public sealed record FederationOutcome(string Status, string Message, FederatedPlan? Plan, IReadOnlyList<OutcomeRow> Rows, IReadOnlyList<string> Diagnostics,
    string? NextCursor = null)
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

    // A number the caller may not read is not silently treated as a match or a miss.
    private static decimal Number(DomainRow row, string measure) => decimal.Parse(
        row.Values.FirstOrDefault(v => v.Key == measure).Value?.ToString()
            ?? throw new DomainAccessDeniedException($"The caller cannot read '{measure}'."),
        System.Globalization.CultureInfo.InvariantCulture);

    private static bool Meets(DomainRow row, ThresholdCondition condition)
    {
        var actual = Number(row, condition.Measure);
        // "average > n" is compared as "sum > n * count", which needs no rounding.
        var limit = condition.Per is { } per ? condition.Number * Number(row, per) : condition.Number;
        return condition.Op switch { "eq" => actual == limit, "gte" => actual >= limit, _ => actual > limit };
    }

    public const int DefaultPageSize = 100;
    public const int MaximumPageSize = 1000;

    private static string Listing(FederatedPlan plan, string asOf) =>
        $"{plan.Steps[0].Domain}.{plan.Steps[0].Capability}|{plan.IntentFingerprint}|{asOf}";

    // A cursor is only a position: the domain checks the caller's claims and tenant again on every page.
    private static string? Position(string listing, string? cursor)
    {
        if (cursor is null) return null;
        var parts = System.Text.Encoding.UTF8.GetString(System.Buffers.Text.Base64Url.DecodeFromChars(cursor)).Split('\n', 2);
        return parts.Length == 2 && parts[0] == listing
            ? parts[1] : throw new ArgumentException("The cursor does not belong to this listing.");
    }

    /// <summary>Tasks each workflow is processing in this process; the router reads it to pick the least busy route.</summary>
    public InFlightLoad Load { get; } = new();

    /// <summary>Asks a workflow by name, or an entry by name: the entry plans every route and runs the least busy one able to process the intent.</summary>
    /// <summary>A record listing returns <paramref name="pageSize"/> rows; pass the outcome's NextCursor back for the next page.</summary>
    public FederationOutcome Ask(string name, string intent, string? bearerToken, string asOf, int? pageSize = null, string? cursor = null)
    {
        if (pageSize is < 1 or > MaximumPageSize) throw new ArgumentException($"page size must be 1-{MaximumPageSize}");
        var diagnostics = new List<string>();
        if (federation.Entry(name) is { } entry)
        {
            var decision = FederatedRouter.Route(federation, entry, intent, Discover(diagnostics), workflowName => Load.Running(workflowName));
            if (!decision.Routed) return new FederationOutcome(decision.Status, decision.Message, decision.Plan, [], diagnostics);
            return Execute(federation.Workflow(decision.Workflow!)!, decision.Plan!, bearerToken, asOf, diagnostics, pageSize, cursor);
        }
        var workflow = federation.Workflow(name) ?? throw new ArgumentException("Unknown workflow " + name);
        var plan = FederatedPlanner.Plan(federation, workflow, intent, Discover(diagnostics));
        if (!plan.Planned) return new FederationOutcome(plan.Status, plan.Message, plan, [], diagnostics);
        return Execute(workflow, plan, bearerToken, asOf, diagnostics, pageSize, cursor);
    }

    private FederationOutcome Execute(Foundgine.Runtime.Configuration.FoundgineYamlFederatedWorkflow workflow, FederatedPlan plan,
        string? bearerToken, string asOf, List<string> diagnostics, int? pageSize, string? cursor)
    {
        if (cursor is not null && !plan.Records) throw new ArgumentException("Only a record listing takes a cursor.");
        var size = pageSize ?? DefaultPageSize;
        var after = plan.Records ? Position(Listing(plan, asOf), cursor) : null;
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
                var response = plan.Records
                    ? plan.Filters is { } filters
                        ? endpoints[step.Domain].ExecuteFiltered(step.Capability, asOf, bearerToken, after, size + 1, filters)
                        : endpoints[step.Domain].ExecutePage(step.Capability, asOf, bearerToken, after, size + 1)
                    : endpoints[step.Domain].Execute(step.Capability, universe, asOf, bearerToken);
                if (!string.Equals(response.Domain, step.Domain, StringComparison.Ordinal) ||
                    !string.Equals(response.Capability, step.Capability, StringComparison.Ordinal) ||
                    !string.Equals(response.Fingerprint, step.MetadataFingerprint, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException(step.Domain + " answered with a domain, capability or metadata fingerprint different from the plan pinned");
                var ids = new List<string>();
                var threshold = plan.Threshold is { } t && t.StepId == step.Id ? t : null;
                foreach (var row in response.Rows)
                {
                    if (threshold is not null && !Meets(row, threshold)) continue;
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
        if (plan.Records)
        {
            // One row per record, holding only the fields the listing publishes.
            var keys = universe!.Where(k => after is null || string.CompareOrdinal(k, after) > 0).Order(StringComparer.Ordinal).ToArray();
            var listed = keys.Take(size).Select(key => new OutcomeRow(values[key]
                .Select(v => KeyValuePair.Create(v.Key[(v.Key.LastIndexOf('.') + 1)..], v.Value)).ToArray())).ToArray();
            var next = keys.Length <= size ? null : System.Buffers.Text.Base64Url.EncodeToString(
                System.Text.Encoding.UTF8.GetBytes($"{Listing(plan, asOf)}\n{keys[size - 1]}"));
            return new FederationOutcome("COMPLETED", $"{listed.Length} record(s).", plan, listed, diagnostics, next);
        }
        var ran = plan.Steps.Where(s => !s.Excluded).Select(s => s.Domain + "." + s.Capability).ToHashSet(StringComparer.Ordinal);
        var rows = new List<OutcomeRow>();
        foreach (var identity in universe!.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal))
        {
            // matched[i] belongs to step i + 1; an excluded step keeps only the subjects it did not return.
            // An alternative step needs only one of its group to match; every other step must.
            var either = matched.Where((_, i) => plan.Steps[i + 1].Alternative).ToArray();
            if (!(plan.Any ? matched.Any(s => s.Contains(identity))
                    : matched.Select((s, i) => plan.Steps[i + 1].Alternative || s.Contains(identity) != plan.Steps[i + 1].Excluded).All(kept => kept)
                        && (either.Length == 0 || either.Any(s => s.Contains(identity))))) continue;
            var fields = new List<KeyValuePair<string, object?>>();
            foreach (var field in workflow.OutputFields)
            {
                if (field.From == "identity") { fields.Add(KeyValuePair.Create<string, object?>(field.Name, identity)); continue; }
                var source = field.From[..field.From.LastIndexOf('.')];
                // With "or", a row need not match every step; a field from a step it did not match is left out.
                if (ran.Contains(source) && values[identity].TryGetValue(field.From, out var value)) fields.Add(KeyValuePair.Create<string, object?>(field.Name, value));
            }
            rows.Add(new OutcomeRow(fields));
        }
        return new FederationOutcome("COMPLETED", $"{rows.Count} {workflow.OutputEntity} row(s).", plan, rows, diagnostics);
    }
}
