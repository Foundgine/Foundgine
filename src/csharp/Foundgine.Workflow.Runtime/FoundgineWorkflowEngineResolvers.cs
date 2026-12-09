using Foundgine.Core.Semantic;
using Foundgine.Runtime;
using Foundgine.Runtime.Semantics;
using Microsoft.Extensions.DependencyInjection;

namespace Foundgine.Workflow.Runtime;

/// <summary>
/// Multi-release host: resolves the step's <c>@label</c> through the versioned runtime catalogue. Each step holds an
/// execution lease, so a release being retired drains in-flight workflow steps before it completes retirement, and a
/// retiring or retired release fails closed.
/// </summary>
public sealed class FoundgineVersionedWorkflowEngineResolver(
    IFoundgineVersionedRuntimeCatalog runtimes, IFoundgineModelCatalog models) : IFoundgineWorkflowEngineResolver
{
    private readonly IFoundgineVersionedRuntimeCatalog _runtimes = runtimes ?? throw new ArgumentNullException(nameof(runtimes));
    private readonly IFoundgineModelCatalog _models = models ?? throw new ArgumentNullException(nameof(models));

    public FoundgineWorkflowEngineLease Acquire(string modelLabel)
    {
        var registration = _models.Get(modelLabel);
        var lease = _runtimes.Acquire(registration.Label);
        try { return new FoundgineWorkflowEngineLease(lease.Engine, registration.Model, lease.Dispose); }
        catch { lease.Dispose(); throw; }
    }
}

/// <summary>
/// Single-release host: one engine and its model. The step's <c>@label</c> must equal the model's release label
/// (or the explicitly configured label when the model carries none), so a v2 step can never run against a v1 model.
/// </summary>
public sealed class FoundgineSingleModelWorkflowEngineResolver : IFoundgineWorkflowEngineResolver
{
    private readonly IFoundgineExecutor _executor;
    private readonly SemanticModel _model;
    private readonly string _label;

    public FoundgineSingleModelWorkflowEngineResolver(IFoundgineExecutor executor, SemanticModel model, string? label = null)
    {
        _executor = executor ?? throw new ArgumentNullException(nameof(executor));
        ArgumentNullException.ThrowIfNull(model);
        _model = model.Freeze();
        var effective = _model.VersionLabel ?? label
            ?? throw new ArgumentException("The semantic model has no release label; pass the label it serves.", nameof(label));
        if (label is not null && _model.VersionLabel is not null &&
            !string.Equals(ModelVersionLabel.Normalize(label), _model.VersionLabel, StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException($"Label '{label}' does not match the model's release label '{_model.VersionLabel}'.", nameof(label));
        _label = ModelVersionLabel.Normalize(effective);
    }

    public FoundgineWorkflowEngineLease Acquire(string modelLabel) =>
        string.Equals(ModelVersionLabel.Normalize(modelLabel), _label, StringComparison.OrdinalIgnoreCase)
            ? new FoundgineWorkflowEngineLease(_executor, _model)
            : throw new StitchingException($"This worker serves semantic model '{_label}', not '{modelLabel}'.");
}

public static class FoundgineWorkflowRuntimeServiceCollectionExtensions
{
    /// <summary>
    /// Registers the compiled YAML workflow catalogue and binds its operation port to the Foundgine runtime registered by
    /// <c>AddFoundgine</c>. Requires a registered <see cref="ISemanticWorkflowStepAuthorization"/> and
    /// <see cref="IFoundgineWorkflowSecurityContextResolver"/> (host identity state; never caller input). Hosts with a
    /// model catalogue use the versioned resolver; single-model hosts must pass <paramref name="singleModelLabel"/>
    /// unless their model already carries a release label.
    /// </summary>
    public static IServiceCollection AddFoundgineCompiledWorkflows(this IServiceCollection services,
        CompiledSemanticWorkflowCatalog catalog, IEnumerable<FoundgineWorkflowIntegrationBinding> bindings,
        SemanticModel? singleModel = null, string? singleModelLabel = null)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(catalog);
        var frozenBindings = (bindings ?? throw new ArgumentNullException(nameof(bindings))).ToArray();
        services.AddSingleton(catalog);
        services.AddSingleton<IFoundgineWorkflowEngineResolver>(sp =>
        {
            var runtimes = sp.GetService<IFoundgineVersionedRuntimeCatalog>();
            var models = sp.GetService<IFoundgineModelCatalog>();
            if (runtimes is not null && models is not null) return new FoundgineVersionedWorkflowEngineResolver(runtimes, models);
            var model = singleModel ?? throw new InvalidOperationException(
                "No Foundgine model catalogue is registered; pass the single semantic model this worker serves.");
            return new FoundgineSingleModelWorkflowEngineResolver(sp.GetRequiredService<IFoundgineExecutor>(), model, singleModelLabel);
        });
        services.AddSingleton<ISemanticWorkflowOperationExecutor>(sp => new FoundgineSemanticWorkflowOperationExecutor(
            frozenBindings, sp.GetRequiredService<IFoundgineWorkflowEngineResolver>(),
            sp.GetRequiredService<IFoundgineWorkflowSecurityContextResolver>()));
        services.AddSingleton(sp => new CompiledSemanticWorkflowExecutor(sp.GetRequiredService<CompiledSemanticWorkflowCatalog>(),
            sp.GetRequiredService<ISemanticWorkflowStepAuthorization>(), sp.GetRequiredService<ISemanticWorkflowOperationExecutor>()));
        return services;
    }
}
