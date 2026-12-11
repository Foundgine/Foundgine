using System;
using System.Collections.Generic;
using System.Linq;
using System.Globalization;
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
        IReadOnlyDictionary<string, string>? selectedVersions = null,
        IReadOnlyDictionary<string, Type>? hostPropertyTypes = null)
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
                if (semantic?["aliasWeights"] is JsonObject weightedAliases)
                    foreach (var (alias, weightNode) in weightedAliases)
                        entity.Alias(alias, weightNode?.GetValue<int>()
                            ?? throw new FoundgineYamlConfigurationException([$"Alias weight for '{alias}' on '{binding.Name}' is missing."]));
                foreach (var property in properties)
                {
                    var name = Text(property["name"]);
                    var includeInSemanticModel = property["semantic"] is not JsonValue semanticNode
                        || !semanticNode.TryGetValue<bool>(out var semanticEnabled)
                        || semanticEnabled;
                    if (!includeInSemanticModel)
                    {
                        if (string.Equals(name, identityName, StringComparison.OrdinalIgnoreCase))
                            throw new FoundgineYamlConfigurationException([$"Identity property '{binding.Name}.{name}' cannot be excluded from the semantic model."]);
                        continue;
                    }
                    var typeKey = $"{binding.Name}.{name}";
                    var type = hostPropertyTypes is not null && hostPropertyTypes.TryGetValue(typeKey, out var hostType)
                        ? hostType
                        : ClrType(Text(property["type"]));
                    var capabilities = ParseCapabilities(property["capabilities"], binding.Name, name);
                    bool? nullable = property["nullable"] is JsonValue nullableNode
                        ? nullableNode.GetValue<bool>()
                        : property["required"] is JsonValue requiredNode
                            ? !requiredNode.GetValue<bool>()
                            : false;
                    var classification = property["classification"]?.GetValue<string>();
                    var fieldId = FieldId.Create(binding.Name, name);
                    entity.Field(fieldId, name, type, SemanticType.FromClrType(type), capabilities, nullable, classification);
                    foreach (var alias in Strings(property["aliases"])) entity.FieldAlias(fieldId, alias);
                    if (property["aliasWeights"] is JsonObject weightedFieldAliases)
                        foreach (var (alias, weightNode) in weightedFieldAliases)
                            entity.FieldAlias(fieldId, alias, weightNode?.GetValue<int>()
                                ?? throw new FoundgineYamlConfigurationException([$"Field alias weight for '{alias}' on '{binding.Name}.{name}' is missing."]));
                    foreach (var constraint in (property["constraints"] as JsonArray ?? new JsonArray()).OfType<JsonObject>())
                        entity.Constraint(fieldId, ParseConstraint(constraint, binding.Name, name));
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
                    if (relationship["aliasWeights"] is JsonObject relationshipAliases)
                        foreach (var (alias, weightNode) in relationshipAliases)
                            entity.RelationshipAlias(relationshipId, alias, weightNode?.GetValue<int>()
                                ?? throw new FoundgineYamlConfigurationException([$"Relationship alias weight for '{alias}' on '{binding.Name}.{relationshipName}' is missing."]));
                }
            });
        }

        return builder.Build().WithVersionLabel(plan.DomainVersion).Freeze();
    }

    /// <summary>Registers the compiled semantic contract as an overlay in the existing metadata registry.</summary>
    public static SemanticModel RegisterSemanticOverlay(
        FoundgineYamlCompilation compilation,
        MetadataRegistry registry,
        IReadOnlyDictionary<string, string>? selectedVersions = null,
        IReadOnlyDictionary<string, Type>? hostPropertyTypes = null)
    {
        ArgumentNullException.ThrowIfNull(registry);
        var model = Compile(compilation, selectedVersions, hostPropertyTypes);
        registry.RegisterSemanticOverlay(model);
        return model;
    }

    /// <summary>Creates the existing model catalog with the YAML domain release as its explicit label.</summary>
    public static FoundgineModelCatalog CreateModelCatalog(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null,
        IReadOnlyDictionary<string, Type>? hostPropertyTypes = null)
    {
        var model = Compile(compilation, selectedVersions, hostPropertyTypes);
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


    private static SemanticFieldCapabilities ParseCapabilities(JsonNode? node, string entity, string field)
    {
        if (node is null) return SemanticFieldCapabilities.Default;
        var names = Strings(node).ToArray();
        if (names.Length == 0)
            throw new FoundgineYamlConfigurationException([$"Capabilities for '{entity}.{field}' must be a non-empty list."]);
        var result = SemanticFieldCapabilities.None;
        foreach (var name in names)
        {
            if (!Enum.TryParse<SemanticFieldCapabilities>(name, ignoreCase: true, out var capability)
                || !Enum.IsDefined(capability))
                throw new FoundgineYamlConfigurationException([$"Unsupported semantic capability '{name}' on '{entity}.{field}'."]);
            result |= capability;
        }
        return result;
    }

    private static SemanticConstraint ParseConstraint(JsonObject node, string entity, string field)
    {
        var kind = Text(node["kind"]);
        return kind switch
        {
            "pattern" => SemanticConstraint.Pattern(Text(node["value"])),
            "range" => SemanticConstraint.Range(Decimal(node["minimum"]), Decimal(node["maximum"])),
            "temporal" => SemanticConstraint.Temporal(Text(node["value"])),
            "currency" => SemanticConstraint.Currency(Text(node["value"])),
            "countryCode" => SemanticConstraint.CountryCode(Text(node["value"])),
            _ => throw new FoundgineYamlConfigurationException([$"Unsupported semantic constraint '{kind}' on '{entity}.{field}'."])
        };
    }

    private static decimal? Decimal(JsonNode? node) => node is null
        ? null
        : decimal.Parse(node.ToString(), NumberStyles.Number, CultureInfo.InvariantCulture);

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
