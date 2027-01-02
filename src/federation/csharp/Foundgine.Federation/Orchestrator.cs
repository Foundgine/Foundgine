namespace Foundgine.Federation;

public sealed record OutcomeRow(IReadOnlyList<KeyValuePair<string, object?>> Fields)
{
    public object? Get(string name) => Fields.FirstOrDefault(f => f.Key == name).Value;
}

/// <summary>What one domain knew about the subjects it was asked about. <c>Recognised</c> is null when it keeps no register.</summary>
public sealed record DomainRecognition(string Domain, int Asked, int? Recognised, IReadOnlyList<string> Unrecognised);

public sealed record FederationOutcome(string Status, string Message, FederatedPlan? Plan, IReadOnlyList<OutcomeRow> Rows, IReadOnlyList<string> Diagnostics,
    string? NextCursor = null)
{
    /// <summary>One entry per domain joined onto the subject's domain.</summary>
    public IReadOnlyList<DomainRecognition> Coverage { get; init; } = [];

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
        if (condition.Op is "missing" or "present")
        {
            var found = row.Values.Where(v => v.Key == condition.Measure).ToArray();
            if (found.Length == 0) throw new DomainAccessDeniedException($"The caller cannot read '{condition.Measure}'.");
            return string.IsNullOrWhiteSpace(found[0].Value?.ToString()) == (condition.Op == "missing");
        }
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

    // Reads every page of a listing, then returns the one number asked for.
    private FederationOutcome Summarize(FederatedPlan plan, Summary summary, string? bearerToken, string asOf, List<string> diagnostics)
    {
        var step = plan.Steps[0];
        var count = 0;
        var values = new List<decimal>();
        string? after = null;
        try
        {
            while (true)
            {
                var response = endpoints[step.Domain].ExecutePage(step.Capability, asOf, bearerToken, after, MaximumPageSize);
                if (!string.Equals(response.Domain, step.Domain, StringComparison.Ordinal) ||
                    !string.Equals(response.Capability, step.Capability, StringComparison.Ordinal) ||
                    !string.Equals(response.Fingerprint, step.MetadataFingerprint, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException(step.Domain + " answered with a domain, capability or metadata fingerprint different from the plan pinned");
                if (response.Rows.Count == 0) break;
                var last = response.Rows.Select(r => r.Identity).Max(StringComparer.Ordinal)!;
                if (after is not null && string.CompareOrdinal(last, after) <= 0)
                    throw new InvalidOperationException(step.Domain + " did not advance the page");
                after = last;
                foreach (var row in response.Rows)
                {
                    count++;
                    if (summary.Measure is null) continue;
                    var found = row.Values.Where(v => v.Key == summary.Measure).ToArray();
                    if (found.Length == 0) throw new DomainAccessDeniedException($"The caller cannot read '{summary.Measure}'.");
                    if (found[0].Value is { } value)
                        values.Add(decimal.Parse(value.ToString()!, System.Globalization.CultureInfo.InvariantCulture));
                }
            }
        }
        catch (DomainAccessDeniedException e)
        {
            return new FederationOutcome("DENIED", e.Message, plan, [], diagnostics);
        }
        // An average of nothing has no value, so the field is left out.
        var fields = new List<KeyValuePair<string, object?>>();
        if (summary.Op == "count")
            fields.Add(KeyValuePair.Create<string, object?>(summary.Field, count.ToString(System.Globalization.CultureInfo.InvariantCulture)));
        else if (values.Count > 0)
            fields.Add(KeyValuePair.Create<string, object?>(summary.Field, Math.Round(values.Sum() / values.Count, 2, MidpointRounding.AwayFromZero)
                .ToString("F2", System.Globalization.CultureInfo.InvariantCulture)));
        return new FederationOutcome("COMPLETED", "1 summary row.", plan, [new OutcomeRow(fields)], diagnostics);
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
            if (!decision.Routed) return Refused(decision.Status, decision.Message, decision.Plan, bearerToken, diagnostics);
            return Execute(federation.Workflow(decision.Workflow!)!, decision.Plan!, bearerToken, asOf, diagnostics, pageSize, cursor);
        }
        var workflow = federation.Workflow(name) ?? throw new ArgumentException("Unknown workflow " + name);
        var plan = FederatedPlanner.Plan(federation, workflow, intent, Discover(diagnostics));
        if (!plan.Planned) return Refused(plan.Status, plan.Message, plan, bearerToken, diagnostics);
        return Execute(workflow, plan, bearerToken, asOf, diagnostics, pageSize, cursor);
    }

    // Nothing runs either way. A refused plan that names steps says DENIED to a caller who could not have run them.
    private FederationOutcome Refused(string status, string message, FederatedPlan? plan, string? bearerToken, List<string> diagnostics)
    {
        if (status == "UNSUPPORTED" && plan is { Steps.Count: > 0 })
        {
            var claims = callerClaimsResolver.ResolveClaims(bearerToken);
            var denied = plan.Steps.Where(s => !s.RequiredClaims.All(claims.Contains)).Select(s => s.Domain + "." + s.Capability).ToArray();
            if (denied.Length > 0)
                return new FederationOutcome("DENIED", $"The caller is not authorized for: {string.Join(", ", denied)}.", plan, [], diagnostics);
        }
        return new FederationOutcome(status, message, plan!, [], diagnostics);
    }

    private FederationOutcome Execute(Foundgine.Runtime.Configuration.FoundgineYamlFederatedWorkflow workflow, FederatedPlan plan,
        string? bearerToken, string asOf, List<string> diagnostics, int? pageSize, string? cursor)
    {
        if (cursor is not null && (!plan.Records || plan.Summary is not null)) throw new ArgumentException("Only a record listing takes a cursor.");
        var size = pageSize ?? DefaultPageSize;
        var after = plan.Records ? Position(Listing(plan, asOf), cursor) : null;
        using var counted = Load.Begin(workflow.Name);

        // Fail closed before any domain call: the caller's trusted claims must cover every planned step.
        // A resolver that reports no tenant is left to the domain, which refuses to read without one.
        var tenant = federation.Tenants.Count == 0 ? null : callerClaimsResolver.Resolve(bearerToken).Tenant;
        if (tenant is not null && !federation.AdmitsTenant(tenant))
            return new FederationOutcome("DENIED", "The caller's tenant is not recognised.", plan, [], diagnostics);

        var claims = callerClaimsResolver.ResolveClaims(bearerToken);
        var denied = plan.Steps.Where(s => !s.RequiredClaims.All(claims.Contains)).Select(s => s.Domain + "." + s.Capability).ToArray();
        if (denied.Length > 0)
            return new FederationOutcome("DENIED", $"The caller is not authorized for: {string.Join(", ", denied)}.", plan, [], diagnostics);

        if (plan.Records && plan.Summary is { } summary)
            return Summarize(plan, summary, bearerToken, asOf, diagnostics);

        var values = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal); // identity -> "domain.capability.measure" -> value
        IReadOnlyList<string>? universe = null;
        var matched = new List<HashSet<string>>();
        var registers = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal); // domain -> subjects it knows
        var unknown = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal); // domain -> subjects it does not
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
                if (universe is not null && federation.Domains.First(d => d.Name == step.Domain).IdentityRegister is not null)
                {
                    // A host that should report recognition and does not must not read as "knows nobody is missing".
                    var known = response.Recognised
                        ?? throw new InvalidOperationException(step.Domain + " did not report which identities it recognises");
                    // A returned row is evidence too, so it is never counted as unknown.
                    var seen = known.Concat(response.Rows.Select(r => r.Identity)).ToHashSet(StringComparer.Ordinal);
                    if (!registers.TryGetValue(step.Domain, out var all)) registers[step.Domain] = all = new(StringComparer.Ordinal);
                    all.UnionWith(seen);
                    unknown[step.Domain] = universe.Where(i => !all.Contains(i)).ToHashSet(StringComparer.Ordinal);
                }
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
        bool Unknown(string domain, string identity) => unknown.TryGetValue(domain, out var missing) && missing.Contains(identity);
        foreach (var identity in universe!.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal))
        {
            // matched[i] belongs to step i + 1; an excluded step keeps only the subjects it did not return.
            // An alternative step needs only one of its group to match; every other step must.
            var either = matched.Where((_, i) => plan.Steps[i + 1].Alternative).ToArray();
            if (!(plan.Any ? matched.Any(s => s.Contains(identity))
                    : matched.Select((s, i) => plan.Summary?.StepId == plan.Steps[i + 1].Id || plan.Steps[i + 1].Alternative || (s.Contains(identity) != plan.Steps[i + 1].Excluded
                        && !(plan.Steps[i + 1].Excluded && Unknown(plan.Steps[i + 1].Domain, identity)))).All(kept => kept)
                        && (either.Length == 0 || either.Any(s => s.Contains(identity))))) continue;
            var fields = new List<KeyValuePair<string, object?>>();
            foreach (var field in workflow.OutputFields)
            {
                if (field.From == "identity") { fields.Add(KeyValuePair.Create<string, object?>(field.Name, identity)); continue; }
                var source = field.From[..field.From.LastIndexOf('.')];
                // With "or", a row need not match every step; a field from a step it did not match is left out.
                if (ran.Contains(source) && values[identity].TryGetValue(field.From, out var value)) fields.Add(KeyValuePair.Create<string, object?>(field.Name, value));
            }
            // Every subject is listed; one the step did not return has none.
            if (plan.Summary is { Op: "perSubject" } each)
            {
                var step = plan.Steps.First(s => s.Id == each.StepId);
                var returned = values[identity].Keys.Any(k => k.StartsWith($"{step.Domain}.{step.Capability}.", StringComparison.Ordinal));
                var found = values[identity].GetValueOrDefault($"{step.Domain}.{step.Capability}.{each.Measure}");
                // A returned row without the count means the caller may not read it; "0" would be false.
                if (found is null && returned)
                    return new FederationOutcome("DENIED", $"The caller cannot read '{each.Measure}'.", plan, [], diagnostics);
                // The workflow may already publish this count; replace it in place rather than list it twice.
                var count = KeyValuePair.Create<string, object?>(each.Field, found ?? "0");
                var at = fields.FindIndex(x => x.Key == each.Field);
                // Unknown to the domain is not zero: the count is left out and Coverage names the subject.
                if (!Unknown(step.Domain, identity)) { if (at < 0) fields.Add(count); else fields[at] = count; }
            }
            rows.Add(new OutcomeRow(fields));
        }
        var coverage = plan.Steps.Skip(1).Select(s => s.Domain).Where(d => d != plan.Steps[0].Domain)
            .Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal)
            .Select(d => unknown.TryGetValue(d, out var missing)
                ? new DomainRecognition(d, universe!.Count, universe.Count - missing.Count, missing.Order(StringComparer.Ordinal).ToArray())
                : new DomainRecognition(d, universe!.Count, null, []))
            .ToArray();
        var gaps = coverage.SelectMany(c => c.Unrecognised).Distinct(StringComparer.Ordinal).Count();
        var message = $"{rows.Count} {workflow.OutputEntity} row(s)."
            + (gaps == 0 ? "" : $" {gaps} subject(s) are unknown to at least one domain; see coverage.");
        return new FederationOutcome("COMPLETED", message, plan, rows, diagnostics) { Coverage = coverage };
    }
}
