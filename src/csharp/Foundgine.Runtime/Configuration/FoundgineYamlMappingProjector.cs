using System;
using System.Collections.Generic;
using System.Linq;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.Runtime.Configuration;

/// <summary>Host-owned value transformation referenced by a YAML mapping's transformRef. Must be pure and side-effect free.</summary>
public interface IFoundgineYamlTransformation
{
    object? Transform(object? value, string mappingId);
}

/// <summary>
/// Applies the declared mappings between source rows/requests and semantic values. Response projection converts every
/// declared property to its semantic type; request building maps semantic input to source request parameters.
/// Transformation services are resolved from the host at construction, so an unresolved reference fails before execution.
/// </summary>
public sealed class FoundgineYamlMappingProjector
{
    private static readonly HashSet<string> ResponseKinds = new(StringComparer.Ordinal) { "property", "response", "transformation" };
    private readonly IntegrationMetadata _integration;
    private readonly Dictionary<string, IFoundgineYamlTransformation> _transformations = new(StringComparer.Ordinal);

    public FoundgineYamlMappingProjector(IntegrationMetadata integration, Func<string, IFoundgineYamlTransformation?> resolveTransformation)
    {
        _integration = integration ?? throw new ArgumentNullException(nameof(integration));
        ArgumentNullException.ThrowIfNull(resolveTransformation);
        foreach (var mapping in integration.Mappings.Where(x => x.TransformRef is not null))
            if (!_transformations.ContainsKey(mapping.TransformRef!))
                _transformations.Add(mapping.TransformRef!, resolveTransformation(mapping.TransformRef!)
                    ?? throw new InvalidOperationException($"Host transformation '{mapping.TransformRef}' is not registered."));
    }

    /// <summary>Projects one source row onto the declared semantic properties of a model.</summary>
    public IReadOnlyDictionary<string, object?> ProjectResponse(string modelName, string modelVersion,
        IReadOnlyDictionary<string, object?> sourceRow)
    {
        ArgumentNullException.ThrowIfNull(sourceRow);
        var model = _integration.Models.FirstOrDefault(x => x.Name == modelName && x.Version == modelVersion)
            ?? throw new InvalidOperationException($"Model '{modelName}' version '{modelVersion}' is not part of this integration.");
        var result = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var property in model.Properties)
        {
            var path = $"{modelName}.{property.Name}";
            var mapping = _integration.Mappings.FirstOrDefault(x => ResponseKinds.Contains(x.Kind) && TargetPath(x.Target) == path);
            var field = mapping is null ? property.Name : Last(mapping.Source);
            sourceRow.TryGetValue(field, out var value);
            if (mapping is not null)
            {
                if (value is null && mapping.Required)
                    throw new FoundgineYamlConversionException(path, property.Type, "a required source value is missing");
                if (mapping.TransformRef is not null)
                    value = _transformations[mapping.TransformRef].Transform(value, mapping.Id);
            }
            result[property.Name] = FoundgineYamlValueConverter.Convert(value, property.Type, property.Nullable, path);
        }
        return result;
    }

    /// <summary>Maps semantic input values to source request parameters using the declared request mappings.</summary>
    public IReadOnlyDictionary<string, object?> BuildRequest(IReadOnlyDictionary<string, object?> semanticInput)
    {
        ArgumentNullException.ThrowIfNull(semanticInput);
        var parameters = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var mapping in _integration.Mappings.Where(x => x.Kind == "request"))
        {
            semanticInput.TryGetValue(Last(mapping.Source), out var value);
            if (value is null && mapping.Required)
                throw new InvalidOperationException($"Request mapping '{mapping.Id}' requires a value for '{mapping.Source}'.");
            if (mapping.TransformRef is not null)
                value = _transformations[mapping.TransformRef].Transform(value, mapping.Id);
            parameters[Last(mapping.Target)] = value;
        }
        return parameters;
    }

    private static string Last(string path) => path[(path.LastIndexOf('.') + 1)..];

    /// <summary>Normalizes a mapping target to Model.Property, ignoring any leading source qualifier.</summary>
    private static string TargetPath(string target)
    {
        var parts = target.Split('.');
        return parts.Length < 2 ? target : parts[^2] + "." + parts[^1];
    }
}
