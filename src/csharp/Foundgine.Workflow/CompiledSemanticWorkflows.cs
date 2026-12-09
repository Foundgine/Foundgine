using System.Collections;
using System.Globalization;

namespace Foundgine.Workflow;

public sealed record SemanticWorkflowEvidenceReference(string Name, string Version);
public sealed record SemanticWorkflowRelationship(string From, string Name, string Cardinality, string ParentProperty, string ChildProperty);
public sealed record SemanticWorkflowStep(
    string Id, string Operation, string Model, string Integration, string Adapter, string Provider, string Capability,
    IReadOnlyList<string> Select, IReadOnlyList<string> JoinFields, IReadOnlyList<string> After, IReadOnlyList<string> RequiredClaims,
    IReadOnlyDictionary<string, string> InputBindings, SemanticWorkflowRelationship? Via);
public sealed record CompiledSemanticWorkflow(string Name, string Description, SemanticWorkflowEvidenceReference? Input,
    IReadOnlyList<string> RequiredClaims, IReadOnlyList<IReadOnlyList<string>> Waves,
    IReadOnlyList<SemanticWorkflowStep> Steps);
public sealed record SemanticWorkflowOperationCall(string Workflow, SemanticWorkflowStep Step,
    IReadOnlyDictionary<string, object?> InputEvidence, IReadOnlyDictionary<string, object?> Filters,
    IReadOnlyList<object?> ParentKeys, string? ParentRelationship)
{
    /// <summary>Opaque host-minted reference the operation port resolves to a trusted security/execution scope.</summary>
    public string? SecurityContextReference { get; init; }
}
public sealed record SemanticWorkflowExecutionResult(string Workflow,
    IReadOnlyDictionary<string, IReadOnlyList<IReadOnlyDictionary<string, object?>>> Steps);

/// <summary>Host-owned port that executes one compiler-resolved integration operation using Foundgine providers.</summary>
public interface ISemanticWorkflowOperationExecutor
{
    Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> ExecuteAsync(SemanticWorkflowOperationCall call,
        CancellationToken cancellationToken = default);
}

/// <summary>Re-authorizes each generated integration step; service-level authorization alone is not sufficient.</summary>
public interface ISemanticWorkflowStepAuthorization
{
    Task AuthorizeAsync(string securityContextReference, string workflow, SemanticWorkflowStep step,
        CancellationToken cancellationToken = default);
}

/// <summary>
/// Immutable catalogue parsed from compiler output (workflow-mappings.v1.json). Parse and install it at worker startup,
/// never from replay-sensitive Temporal workflow code.
/// </summary>
public sealed class CompiledSemanticWorkflowCatalog
{
    private readonly IReadOnlyDictionary<string, CompiledSemanticWorkflow> _workflows;
    private CompiledSemanticWorkflowCatalog(IReadOnlyDictionary<string, CompiledSemanticWorkflow> workflows) => _workflows = workflows;
    public CompiledSemanticWorkflow Get(string name) => _workflows.TryGetValue(name, out var plan)
        ? plan : throw new StitchingException($"No compiled semantic workflow '{name}' is registered.");

    public static CompiledSemanticWorkflowCatalog FromJson(string json)
    {
        var root = Map(WorkflowJson.Parse(json));
        var entries = Map(root.GetValueOrDefault("entries"));
        var plans = new Dictionary<string, CompiledSemanticWorkflow>(StringComparer.Ordinal);
        foreach (var (name, raw) in entries)
        {
            var entry = Map(raw);
            var input = entry.GetValueOrDefault("input") is { } inputRaw
                ? new SemanticWorkflowEvidenceReference(Text(Map(inputRaw), "name"), Text(Map(inputRaw), "version")) : null;
            var steps = List(entry.GetValueOrDefault("steps")).Select(ParseStep).ToArray();
            var waves = List(entry.GetValueOrDefault("waves")).Select(x => (IReadOnlyList<string>)List(x).Select(Text).ToArray()).ToArray();
            var plan = new CompiledSemanticWorkflow(name, entry.GetValueOrDefault("description") as string ?? "", input,
                Strings(entry.GetValueOrDefault("requiredClaims")), waves, steps);
            Validate(plan);
            if (!plans.TryAdd(name, plan)) throw new StitchingException($"Duplicate compiled workflow '{name}'.");
        }
        if (plans.Count == 0) throw new StitchingException("Compiled semantic workflow catalogue is empty.");
        return new CompiledSemanticWorkflowCatalog(plans);
    }

    private static SemanticWorkflowStep ParseStep(object? raw)
    {
        var s = Map(raw);
        SemanticWorkflowRelationship? via = null;
        if (s.GetValueOrDefault("via") is { } v)
        {
            var m = Map(v);
            via = new SemanticWorkflowRelationship(Text(m, "from"), Text(m, "relationship"), Text(m, "cardinality"),
                Text(m, "parentProperty"), Text(m, "childProperty"));
        }
        var bindings = s.GetValueOrDefault("inputBindings") is { } b
            ? Map(b).ToDictionary(x => x.Key, x => Text(x.Value), StringComparer.Ordinal)
            : new Dictionary<string, string>(StringComparer.Ordinal);
        return new SemanticWorkflowStep(Text(s, "id"), Text(s, "operation"), Text(s, "model"), Text(s, "integration"),
            Text(s, "adapter"), Text(s, "provider"), Text(s, "capability"), Strings(s.GetValueOrDefault("select")),
            Strings(s.GetValueOrDefault("joinFields")), Strings(s.GetValueOrDefault("after")), Strings(s.GetValueOrDefault("requiredClaims")), bindings, via);
    }

    private static void Validate(CompiledSemanticWorkflow plan)
    {
        if (string.IsNullOrWhiteSpace(plan.Name) || plan.Steps.Count is < 1 or > 64 || plan.Waves.Count == 0)
            throw new StitchingException("Compiled semantic workflow has invalid identity, steps or waves.");
        if (plan.Input is { } input && (string.IsNullOrWhiteSpace(input.Name) || string.IsNullOrWhiteSpace(input.Version)))
            throw new StitchingException($"Workflow '{plan.Name}' has an invalid input Evidence reference.");
        var byId = new Dictionary<string, SemanticWorkflowStep>(StringComparer.Ordinal);
        foreach (var step in plan.Steps)
        {
            if (string.IsNullOrWhiteSpace(step.Id) || !byId.TryAdd(step.Id, step) ||
                step.Operation is not ("read" or "search") || string.IsNullOrWhiteSpace(step.Model) ||
                !step.Model.Contains('@') || string.IsNullOrWhiteSpace(step.Integration) ||
                string.IsNullOrWhiteSpace(step.Adapter) || string.IsNullOrWhiteSpace(step.Provider) ||
                string.IsNullOrWhiteSpace(step.Capability) || step.Select.Count == 0)
                throw new StitchingException($"Workflow '{plan.Name}' has an invalid compiled step '{step.Id}'.");
            if (step.InputBindings.Count > 0 && plan.Input is null)
                throw new StitchingException($"Step '{step.Id}' binds input fields but workflow '{plan.Name}' declares no input Evidence.");
            if (step.Via is not null && !step.After.Contains(step.Via.From, StringComparer.Ordinal))
                throw new StitchingException($"Step '{step.Id}' does not depend on its relationship parent '{step.Via.From}'.");
        }
        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var wave in plan.Waves)
        {
            if (wave.Count == 0) throw new StitchingException($"Workflow '{plan.Name}' contains an empty dependency wave.");
            foreach (var id in wave)
                if (!byId.ContainsKey(id) || !seen.Add(id)) throw new StitchingException($"Workflow '{plan.Name}' has an unknown or repeated wave step '{id}'.");
            foreach (var id in wave)
                if (byId[id].After.Any(dep => !seen.Contains(dep) || wave.Contains(dep, StringComparer.Ordinal)))
                    throw new StitchingException($"Workflow '{plan.Name}' has an invalid dependency wave for '{id}'.");
        }
        if (seen.Count != byId.Count || byId.Values.Any(s => s.After.Any(dep => !byId.ContainsKey(dep))) ||
            byId.Values.Any(s => s.Via is not null && !byId.ContainsKey(s.Via.From)))
            throw new StitchingException($"Workflow '{plan.Name}' has missing steps or dependencies.");
    }

    internal static IReadOnlyDictionary<string, object?> Map(object? value) => value as IReadOnlyDictionary<string, object?>
        ?? throw new StitchingException("Compiled semantic workflow expected a JSON object.");
    internal static List<object?> List(object? value) => value as List<object?>
        ?? throw new StitchingException("Compiled semantic workflow expected a JSON array.");
    internal static string Text(IReadOnlyDictionary<string, object?> map, string key) => map.GetValueOrDefault(key) as string
        ?? throw new StitchingException($"Compiled semantic workflow field '{key}' must be a string.");
    internal static string Text(object? value) => value as string ?? throw new StitchingException("Compiled semantic workflow value must be a string.");
    internal static IReadOnlyList<string> Strings(object? value) => value is null ? Array.Empty<string>() : List(value).Select(Text).ToArray();
}

/// <summary>Executes the committed compiler output, not handwritten per-Service step lists.</summary>
public sealed class CompiledSemanticWorkflowExecutor(
    CompiledSemanticWorkflowCatalog catalog,
    ISemanticWorkflowStepAuthorization authorization,
    ISemanticWorkflowOperationExecutor operations)
{
    public async Task<SemanticWorkflowExecutionResult> ExecuteAsync(string workflow, string securityContextReference,
        SemanticWorkflowEvidenceReference inputReference, IReadOnlyDictionary<string, object?> inputEvidence,
        CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(securityContextReference);
        ArgumentNullException.ThrowIfNull(inputEvidence);
        var plan = catalog.Get(workflow);
        if (plan.Input is null || inputReference is null || plan.Input != inputReference)
            throw new StitchingException($"Workflow '{workflow}' requires input Evidence '{plan.Input?.Name}@{plan.Input?.Version}'.");
        var results = new Dictionary<string, IReadOnlyList<IReadOnlyDictionary<string, object?>>>(StringComparer.Ordinal);
        foreach (var wave in plan.Waves)
        {
            var pending = wave.Select(async id =>
            {
                var step = plan.Steps.Single(x => x.Id == id);
                await authorization.AuthorizeAsync(securityContextReference, workflow, step, cancellationToken);
                var filters = new Dictionary<string, object?>(StringComparer.Ordinal);
                foreach (var binding in step.InputBindings)
                {
                    if (!inputEvidence.TryGetValue(binding.Value, out var value) || value is null)
                        throw new StitchingException($"Workflow '{workflow}' input Evidence is missing required field '{binding.Value}'.");
                    filters.Add(binding.Key, value);
                }
                IReadOnlyList<object?> parentKeys = Array.Empty<object?>();
                if (step.Via is { } via)
                {
                    var parentRows = results[via.From];
                    var keys = parentRows.Select(row => row.GetValueOrDefault(via.ParentProperty)).Where(x => x is not null)
                        .DistinctBy(WorkflowJson.Canonical).ToArray();
                    if (keys.Length > ExecutionGraph.MaxIn)
                        throw new StitchingException($"Workflow '{workflow}' relationship '{via.Name}' exceeds the maximum of {ExecutionGraph.MaxIn} parent keys.");
                    parentKeys = keys;
                }
                if (step.Via is not null && parentKeys.Count == 0)
                    return (id, (IReadOnlyList<IReadOnlyDictionary<string, object?>>)Array.Empty<IReadOnlyDictionary<string, object?>>());
                var call = new SemanticWorkflowOperationCall(workflow, step, inputEvidence, filters, parentKeys, step.Via?.Name)
                    { SecurityContextReference = securityContextReference };
                var rows = await operations.ExecuteAsync(call, cancellationToken);
                if (rows is null || rows.Count > ExecutionGraph.MaxTake)
                    throw new StitchingException($"Workflow '{workflow}' step '{id}' returned an invalid row count.");
                // Hidden join fields are required too: dependent steps read their parent keys from them.
                foreach (var row in rows)
                    foreach (var field in step.Select.Concat(step.JoinFields))
                        if (row is null || !row.ContainsKey(field)) throw new StitchingException($"Workflow '{workflow}' step '{id}' returned a row without required field '{field}'.");
                return (id, rows);
            }).ToArray();
            foreach (var (id, rows) in await Task.WhenAll(pending)) results.Add(id, rows);
        }
        return new SemanticWorkflowExecutionResult(workflow, results);
    }
}
