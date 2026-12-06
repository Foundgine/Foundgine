using System.Collections.ObjectModel;
using Foundgine.Core.Semantic;
using Foundgine.Core.Abstractions;

namespace Foundgine.Runtime.Semantics;

/// <summary>A registered semantic model and its independent human label and integrity version.</summary>
public sealed record FoundgineModelRegistration(
    string Label,
    SemanticModel Model,
    SemanticVersionSet Versions,
    Foundgine.Core.Semantic.Authorization.ISemanticAuthorizationPolicy? AuthorizationPolicy = null,
    IMutationSchema? MutationSchema = null,
    Foundgine.Core.Execution.Mutation.IMutationBatchExecutionProvider? MutationProvider = null);

/// <summary>Resolves named semantic model releases. The default is explicit and never inferred from label ordering.</summary>
public interface IFoundgineModelCatalog
{
    string DefaultLabel { get; }
    IReadOnlyCollection<string> Labels { get; }
    FoundgineModelRegistration Get(string label);
    FoundgineModelRegistration GetDefault();
}

public sealed class FoundgineModelCatalog : IFoundgineModelCatalog
{
    private readonly IReadOnlyDictionary<string, FoundgineModelRegistration> _models;
    public string DefaultLabel { get; }
    public IReadOnlyCollection<string> Labels => _models.Keys.ToArray();

    public FoundgineModelCatalog(IEnumerable<(string Label, SemanticModel Model)> models, string defaultLabel, IReadOnlyDictionary<string, Foundgine.Core.Semantic.Authorization.ISemanticAuthorizationPolicy>? authorizationPolicies = null,
        IReadOnlyDictionary<string, (IMutationSchema Schema, Foundgine.Core.Execution.Mutation.IMutationBatchExecutionProvider Provider)>? mutationConfigurations = null)
    {
        ArgumentNullException.ThrowIfNull(models);
        defaultLabel = ValidateLabel(defaultLabel);
        var entries = new Dictionary<string, FoundgineModelRegistration>(StringComparer.OrdinalIgnoreCase);
        foreach (var (rawLabel, model) in models)
        {
            var label = ValidateLabel(rawLabel);
            ArgumentNullException.ThrowIfNull(model);
            if (!entries.TryAdd(label, Create(label, model)))
                throw new InvalidOperationException($"Semantic model label '{label}' is registered more than once.");
        }
        if (!entries.ContainsKey(defaultLabel.Trim()))
            throw new InvalidOperationException($"Default semantic model '{defaultLabel}' is not registered.");
        if (authorizationPolicies is not null)
        {
            foreach (var pair in authorizationPolicies)
            {
                if (!entries.TryGetValue(pair.Key, out var registration))
                    throw new InvalidOperationException($"Authorization policy references unknown semantic model '{pair.Key}'.");
                entries[pair.Key] = registration with { AuthorizationPolicy = pair.Value ?? throw new ArgumentNullException(nameof(authorizationPolicies)) };
            }
        }
        if (mutationConfigurations is not null)
        {
            foreach (var pair in mutationConfigurations)
            {
                if (!entries.TryGetValue(pair.Key, out var registration))
                    throw new InvalidOperationException($"Mutation configuration references unknown semantic model '{pair.Key}'.");
                ArgumentNullException.ThrowIfNull(pair.Value.Schema);
                ArgumentNullException.ThrowIfNull(pair.Value.Provider);
                entries[pair.Key] = registration with
                {
                    MutationSchema = pair.Value.Schema,
                    MutationProvider = pair.Value.Provider
                };
            }
        }
        _models = new ReadOnlyDictionary<string, FoundgineModelRegistration>(entries);
        DefaultLabel = defaultLabel;
    }

    private static string ValidateLabel(string label)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(label);
        label = label.Trim();
        if (label.Length > 128 || label.Any(char.IsControl))
            throw new ArgumentException("A model version label must be at most 128 characters and contain no control characters.", nameof(label));
        return label;
    }

    public FoundgineModelRegistration Get(string label)
    {
        label = ValidateLabel(label);
        return _models.TryGetValue(label, out var model)
            ? model
            : throw new KeyNotFoundException($"Semantic model '{label}' is not registered.");
    }

    public FoundgineModelRegistration GetDefault() => Get(DefaultLabel);

    private static FoundgineModelRegistration Create(string label, SemanticModel model)
    {
        var labelled = model.WithVersionLabel(label).Freeze();
        return new FoundgineModelRegistration(label, labelled, SemanticVersionSet.For(labelled));
    }
}
