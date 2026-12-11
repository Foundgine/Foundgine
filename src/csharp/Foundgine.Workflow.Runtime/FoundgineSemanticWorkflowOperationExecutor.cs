using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Intent;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Runtime;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Workflow.Runtime;

/// <summary>
/// Declares that a compiler-selected integration is served by this worker's Foundgine runtime. The compiled step's
/// integration, adapter and provider must all match a binding; anything else fails closed, so a stale or foreign
/// workflow catalogue can never route a step to an integration the host did not configure.
/// </summary>
public sealed record FoundgineWorkflowIntegrationBinding(string Integration, string Adapter, string Provider)
{
    internal void Validate()
    {
        if (string.IsNullOrWhiteSpace(Integration) || string.IsNullOrWhiteSpace(Adapter) || string.IsNullOrWhiteSpace(Provider))
            throw new ArgumentException("Workflow integration bindings require an integration, adapter and provider.");
    }
}

/// <summary>
/// Trusted execution scope minted by the host from the opaque security-context reference: the warrant-backed security
/// context (may be null for hosts that authorize through <c>SemanticAuthorizationContext</c>) and the execution context
/// values (tenant, claim scopes, deadline) consumed by row filters and provider conformance.
/// </summary>
public sealed record FoundgineWorkflowExecutionScope(SecurityExecutionContext? Security, ExecutionContext? Context);

/// <summary>
/// Resolves the opaque reference carried through Temporal into the trusted scope. A missing, expired, revoked or
/// mismatched reference must throw; returning null is also treated as a denial.
/// </summary>
public interface IFoundgineWorkflowSecurityContextResolver
{
    ValueTask<FoundgineWorkflowExecutionScope> ResolveAsync(string securityContextReference, string workflow,
        SemanticWorkflowStep step, CancellationToken cancellationToken = default);
}

/// <summary>An execution engine and the frozen semantic model it was built from, held for one step.</summary>
public sealed class FoundgineWorkflowEngineLease(IFoundgineExecutor executor, SemanticModel model, Action? release = null) : IDisposable
{
    private Action? _release = release;
    public IFoundgineExecutor Executor { get; } = executor ?? throw new ArgumentNullException(nameof(executor));
    public SemanticModel Model { get; } = model ?? throw new ArgumentNullException(nameof(model));
    public void Dispose() => Interlocked.Exchange(ref _release, null)?.Invoke();
}

/// <summary>Resolves the engine for a model release label (the <c>@v1</c> suffix of a compiled step's model).</summary>
public interface IFoundgineWorkflowEngineResolver
{
    FoundgineWorkflowEngineLease Acquire(string modelLabel);
}

/// <summary>
/// Executes one compiled YAML workflow step through the real Foundgine semantic execution pipeline.
/// <para>
/// The step becomes a provider-neutral <see cref="ReadIntent"/>: its root is the step's semantic entity, its selections
/// are the public <c>select</c> fields plus the compiler-generated hidden <c>joinFields</c>, declared input bindings become
/// equality filters and relationship parent keys become an <c>IN</c> filter on the child join property. The intent is
/// executed by <see cref="IFoundgineExecutor.ExecuteAsync(ReadIntent, ExecutionContext?, CancellationToken)"/>, so semantic
/// name resolution, authorization (row filters, field rules, claim scopes), planning, model-version isolation and the
/// configured provider adapter all apply exactly as they do for any other Foundgine read. Nothing here issues SQL or
/// bypasses authorization.
/// </para>
/// <para>
/// Result rows are mapped back by semantic identity (<see cref="ExecutionCellKey"/> entity and field ids), never by the
/// provider's column names, and keyed by the names the compiled step declared.
/// </para>
/// </summary>
public sealed class FoundgineSemanticWorkflowOperationExecutor : ISemanticWorkflowOperationExecutor
{
    private readonly IReadOnlyDictionary<string, FoundgineWorkflowIntegrationBinding> _bindings;
    private readonly IFoundgineWorkflowEngineResolver _engines;
    private readonly IFoundgineWorkflowSecurityContextResolver _security;

    public FoundgineSemanticWorkflowOperationExecutor(IEnumerable<FoundgineWorkflowIntegrationBinding> bindings,
        IFoundgineWorkflowEngineResolver engines, IFoundgineWorkflowSecurityContextResolver security)
    {
        ArgumentNullException.ThrowIfNull(bindings);
        _engines = engines ?? throw new ArgumentNullException(nameof(engines));
        _security = security ?? throw new ArgumentNullException(nameof(security));
        var map = new Dictionary<string, FoundgineWorkflowIntegrationBinding>(StringComparer.Ordinal);
        foreach (var binding in bindings)
        {
            ArgumentNullException.ThrowIfNull(binding);
            binding.Validate();
            if (!map.TryAdd(binding.Integration, binding))
                throw new ArgumentException($"Workflow integration '{binding.Integration}' is bound more than once.");
        }
        if (map.Count == 0) throw new ArgumentException("At least one workflow integration binding is required.");
        _bindings = map;
    }

    public async Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> ExecuteAsync(SemanticWorkflowOperationCall call,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(call);
        cancellationToken.ThrowIfCancellationRequested();
        var step = call.Step;
        if (step.Operation != "read" || step.Capability != "query")
            throw new StitchingException(
                $"Workflow '{call.Workflow}' step '{step.Id}' uses '{step.Operation}/{step.Capability}', which has no Foundgine runtime binding (only read/query).");
        if (!_bindings.TryGetValue(step.Integration, out var binding) ||
            !string.Equals(binding.Adapter, step.Adapter, StringComparison.Ordinal) ||
            !string.Equals(binding.Provider, step.Provider, StringComparison.Ordinal))
            throw new StitchingException(
                $"Workflow '{call.Workflow}' step '{step.Id}' targets integration '{step.Integration}' ({step.Adapter}/{step.Provider}), which this worker does not bind.");
        if (string.IsNullOrWhiteSpace(call.SecurityContextReference))
            throw new UnauthorizedAccessException($"Workflow '{call.Workflow}' step '{step.Id}' has no security-context reference.");
        var (typeName, label) = SplitModel(call.Workflow, step);

        // Static checks first (release, entity, fields): a step this worker cannot serve fails before trust is resolved.
        using var lease = _engines.Acquire(label);
        var entity = ResolveEntity(lease.Model, typeName, call.Workflow, step);
        var outputs = OutputFields(entity, step, call.Workflow);

        // Trust is resolved before any plan is built or provider work happens.
        var scope = await _security.ResolveAsync(call.SecurityContextReference, call.Workflow, step, cancellationToken)
            .ConfigureAwait(false) ?? throw new UnauthorizedAccessException(
                $"Security-context reference for workflow '{call.Workflow}' step '{step.Id}' did not resolve.");
        var intent = BuildIntent(entity, outputs, call, scope.Security);
        if (intent is null) return Array.Empty<IReadOnlyDictionary<string, object?>>();

        var result = await lease.Executor.ExecuteAsync(intent, scope.Context ?? new ExecutionContext(), cancellationToken)
            .ConfigureAwait(false) ?? throw new StitchingException($"Workflow '{call.Workflow}' step '{step.Id}' returned no result.");
        return result.Rows.Select(row => MapRow(row, entity, outputs, call.Workflow, step)).ToArray();
    }

    /// <summary>Builds the ReadIntent for a step; null when a relationship step has no parent keys (nothing to read).</summary>
    internal static ReadIntent? BuildIntent(SemanticEntity entity, IReadOnlyList<(string Name, SemanticField Field)> outputs,
        SemanticWorkflowOperationCall call, SecurityExecutionContext? security)
    {
        var step = call.Step;
        var filters = new List<ReadFilter>();
        foreach (var (name, value) in call.Filters.OrderBy(x => x.Key, StringComparer.Ordinal))
        {
            if (value is null)
                throw new StitchingException($"Workflow '{call.Workflow}' step '{step.Id}' binds a null value to '{name}'.");
            filters.Add(new ReadFieldFilter(Field(entity, name, call.Workflow, step).Name, SemanticFilterOperator.Eq, value));
        }
        if (step.Via is { } via)
        {
            if (call.ParentKeys.Count == 0) return null;
            if (call.ParentKeys.Count > ExecutionGraph.MaxIn)
                throw new StitchingException($"Workflow '{call.Workflow}' relationship '{via.Name}' exceeds {ExecutionGraph.MaxIn} parent keys.");
            if (call.ParentKeys.Any(x => x is null))
                throw new StitchingException($"Workflow '{call.Workflow}' relationship '{via.Name}' received a null parent key.");
            filters.Add(new ReadFieldFilter(Field(entity, via.ChildProperty, call.Workflow, step).Name,
                SemanticFilterOperator.In, call.ParentKeys.ToArray()));
        }
        ReadFilter? filter = filters.Count switch { 0 => null, 1 => filters[0], _ => new ReadAndFilter(filters) };
        return new ReadIntent(
            entity.Name,
            outputs.Select(x => x.Field.Name).Distinct(StringComparer.Ordinal).Select(x => new ReadSelection(Field: x)).ToArray(),
            filter,
            // Deterministic order keeps step results (and the Evidence built from them) stable across executions.
            [new ReadOrder(entity.Identity.Name, SemanticSortDirection.Asc)],
            // One more than the generic limit: an oversized result fails in the executor instead of being silently truncated.
            Limit: ExecutionGraph.MaxTake + 1,
            Security: security);
    }

    internal static IReadOnlyList<(string Name, SemanticField Field)> OutputFields(SemanticEntity entity, SemanticWorkflowStep step,
        string workflow)
    {
        var names = step.Select.Concat(step.JoinFields).Distinct(StringComparer.Ordinal).ToArray();
        if (names.Length > ExecutionGraph.MaxSelect + ExecutionGraph.MaxWhere)
            throw new StitchingException($"Workflow '{workflow}' step '{step.Id}' selects too many fields.");
        return names.Select(name => (name, Field(entity, name, workflow, step))).ToArray();
    }

    internal static IReadOnlyDictionary<string, object?> MapRow(ExecutionRow row, SemanticEntity entity,
        IReadOnlyList<(string Name, SemanticField Field)> outputs, string workflow, SemanticWorkflowStep step)
    {
        var mapped = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var (name, field) in outputs)
        {
            // Root-only plans have one node per entity; take the lowest node id if a provider reports more.
            var cell = row.EffectiveCells
                .Where(x => x.Key.EntityId == entity.Id && x.Key.FieldId == field.Id)
                .OrderBy(x => x.Key.NodeId)
                .Select(x => (Found: true, x.Value))
                .FirstOrDefault();
            if (!cell.Found)
                throw new StitchingException(
                    $"Workflow '{workflow}' step '{step.Id}': the provider returned no value for '{entity.Name}.{field.Name}'.");
            mapped[name] = cell.Value;
        }
        return mapped;
    }

    internal static (string TypeName, string Label) SplitModel(string workflow, SemanticWorkflowStep step)
    {
        var at = step.Model.LastIndexOf('@');
        var typeName = at > 0 ? step.Model[..at] : "";
        var label = at > 0 ? step.Model[(at + 1)..] : "";
        if (typeName.Length == 0 || !ModelVersionLabel.TryNormalize(label, out var normalized))
            throw new StitchingException($"Workflow '{workflow}' step '{step.Id}' has an invalid model reference '{step.Model}'.");
        return (typeName, normalized);
    }

    /// <summary>
    /// Matches the compiled model to a semantic entity: the CLR model type's full name first, then the simple type name
    /// against entity names (never aliases, which are caller vocabulary rather than contract identity).
    /// </summary>
    internal static SemanticEntity ResolveEntity(SemanticModel model, string typeName, string workflow, SemanticWorkflowStep step)
    {
        var byType = model.Entities.Where(x => string.Equals(x.ModelType?.FullName, typeName, StringComparison.Ordinal)).ToArray();
        if (byType.Length == 1) return byType[0];
        var simple = typeName[(typeName.LastIndexOf('.') + 1)..];
        var byName = model.Entities.Where(x => string.Equals(x.Name, simple, StringComparison.Ordinal)).ToArray();
        if (byType.Length == 0 && byName.Length == 1) return byName[0];
        throw new StitchingException(byType.Length + byName.Length == 0
            ? $"Workflow '{workflow}' step '{step.Id}': model '{typeName}' is not in semantic model '{model.VersionLabel}'."
            : $"Workflow '{workflow}' step '{step.Id}': model '{typeName}' matches more than one semantic entity.");
    }

    private static SemanticField Field(SemanticEntity entity, string name, string workflow, SemanticWorkflowStep step)
    {
        // The identity is declared separately from the other fields (SemanticFieldIdentity), as ReadIntentCompiler treats it.
        var fields = entity.Fields.Any(x => x.Id == entity.Identity.FieldId)
            ? entity.Fields
            : entity.Fields.Append(new SemanticField(entity.Identity.FieldId, entity.Identity.Name, typeof(object))).ToArray();
        var exact = fields.Where(x => string.Equals(x.Name, name, StringComparison.Ordinal)).ToArray();
        if (exact.Length == 1) return exact[0];
        var folded = fields.Where(x => string.Equals(x.Name, name, StringComparison.OrdinalIgnoreCase)).ToArray();
        if (exact.Length == 0 && folded.Length == 1) return folded[0];
        throw new StitchingException(
            $"Workflow '{workflow}' step '{step.Id}': field '{name}' does not resolve to exactly one field of '{entity.Name}'.");
    }
}
