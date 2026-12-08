using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json.Nodes;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Semantics;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Materializes the selected YAML v1 model versions as the ordinary Foundgine semantic contract.
/// YAML is a configuration frontend; the result is a frozen SemanticModel and is registered
/// through the existing MetadataRegistry semantic-overlay pipeline.
/// </summary>
public static class FoundgineYamlSemanticModelCompiler
{
    public static SemanticModel Compile(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        ArgumentNullException.ThrowIfNull(compilation);
        var plan = FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation, selectedVersions);
        var sourceModels = (compilation.Document["models"] as JsonArray ?? new JsonArray())
            .OfType<JsonObject>()
            .ToDictionary(x => (Text(x["name"]), Text(x["version"])), x => x);
        var builder = new SemanticModelBuilder();

        foreach (var binding in plan.Models)
        {
            var node = sourceModels[(binding.Name, binding.Version)];
            var properties = (node["properties"] as JsonArray ?? new JsonArray()).OfType<JsonObject>().ToArray();
            var identityName = ResolveIdentityProperty(properties, binding);
            var semantic = node["semantic"] as JsonObject;
            var entityId = EntityId.Create(binding.Name);

            builder.Entity(entityId, binding.Name, entity =>
            {
                entity.Identity(FieldId.Create(binding.Name, identityName), identityName);
                foreach (var alias in Strings(semantic?["aliases"])) entity.Alias(alias);
                foreach (var property in properties)
                {
                    var name = Text(property["name"]);
                    var type = ClrType(Text(property["type"]));
                    var capabilities = SemanticFieldCapabilities.Default;
                    bool? nullable = property["nullable"] is JsonValue nullableNode
                        ? nullableNode.GetValue<bool>()
                        : false;
                    var classification = property["classification"]?.GetValue<string>();
                    entity.Field(FieldId.Create(binding.Name, name), name, type,
                        SemanticType.FromClrType(type), capabilities, nullable, classification);
                }

                foreach (var relationship in (semantic?["relationships"] as JsonArray ?? new JsonArray()).OfType<JsonObject>())
                {
                    var relationshipName = Text(relationship["name"]);
                    var target = Text(relationship["target"]);
                    var cardinality = string.Equals(Text(relationship["cardinality"]), "many", StringComparison.OrdinalIgnoreCase)
                        ? RelationshipCardinality.Many
                        : RelationshipCardinality.One;
                    var relationshipId = RelationshipId.Create(binding.Name, relationshipName);
                    entity.Relationship(relationshipId, relationshipName, EntityId.Create(target), cardinality);
                    foreach (var alias in Strings(relationship["aliases"]))
                        entity.RelationshipAlias(relationshipId, alias);
                }
            });
        }

        return builder.Build().WithVersionLabel(plan.DomainVersion).Freeze();
    }

    /// <summary>Registers the compiled semantic contract as an overlay in the existing metadata registry.</summary>
    public static SemanticModel RegisterSemanticOverlay(
        FoundgineYamlCompilation compilation,
        MetadataRegistry registry,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        ArgumentNullException.ThrowIfNull(registry);
        var model = Compile(compilation, selectedVersions);
        registry.RegisterSemanticOverlay(model);
        return model;
    }

    /// <summary>Creates the existing model catalog with the YAML domain release as its explicit label.</summary>
    public static FoundgineModelCatalog CreateModelCatalog(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        var model = Compile(compilation, selectedVersions);
        var label = model.VersionLabel ?? throw new InvalidOperationException("Compiled YAML model has no release label.");
        return new FoundgineModelCatalog(new[] { (label, model) }, label);
    }

    private static string ResolveIdentityProperty(
        IReadOnlyList<JsonObject> properties,
        FoundgineYamlModelBinding binding)
    {
        var explicitlyIdentified = properties.Where(x =>
            string.Equals(OptionalText(x["classification"]), "identifier", StringComparison.OrdinalIgnoreCase)).ToArray();
        if (explicitlyIdentified.Length > 1)
            throw new FoundgineYamlConfigurationException([$"Model '{binding.Name}' version '{binding.Version}' declares multiple identifier properties."]);
        if (explicitlyIdentified.Length == 1) return Text(explicitlyIdentified[0]["name"]);

        var conventional = properties.FirstOrDefault(x => string.Equals(Text(x["name"]), "Id", StringComparison.OrdinalIgnoreCase));
        if (conventional is not null) return Text(conventional["name"]);

        if (binding.Database is not null)
        {
            var keyProperties = binding.Database.PropertyMappings
                .Where(mapping => binding.Database.Key.Contains(mapping.Value, StringComparer.OrdinalIgnoreCase))
                .Select(mapping => mapping.Key).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
            if (keyProperties.Length == 1 && properties.Any(x => string.Equals(Text(x["name"]), keyProperties[0], StringComparison.OrdinalIgnoreCase)))
                return keyProperties[0];
        }

        throw new FoundgineYamlConfigurationException([
            $"Model '{binding.Name}' version '{binding.Version}' must identify one property using classification: identifier, the conventional Id name, or a DB key mapping."]);
    }

    private static Type ClrType(string type) => type switch
    {
        "string" => typeof(string),
        "boolean" => typeof(bool),
        "int32" => typeof(int),
        "int64" => typeof(long),
        "decimal" => typeof(decimal),
        "float32" => typeof(float),
        "float64" => typeof(double),
        "uuid" => typeof(Guid),
        "date" => typeof(DateTime),
        "time" => typeof(DateTime),
        "datetime" => typeof(DateTime),
        "binary" => typeof(byte[]),
        "object" => typeof(object),
        "array" => typeof(object[]),
        _ => throw new FoundgineYamlConfigurationException([$"Unsupported semantic property type '{type}'."])
    };

    private static IEnumerable<string> Strings(JsonNode? node) => node is JsonArray array
        ? array.Select(Text).Where(x => !string.IsNullOrWhiteSpace(x))
        : Array.Empty<string>();

    private static string? OptionalText(JsonNode? node) => node?.GetValue<string>();

    private static string Text(JsonNode? node) => OptionalText(node)
        ?? throw new FoundgineYamlConfigurationException(["A required YAML string value is missing."]);
}
