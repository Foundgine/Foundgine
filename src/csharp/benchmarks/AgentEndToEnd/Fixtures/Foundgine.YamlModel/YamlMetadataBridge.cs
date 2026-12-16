using System.Text.Json.Nodes;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;

namespace Foundgine.Benchmarks.YamlModel;

/// <summary>Options that adapt a YAML contract to the physical database a benchmark runs against.</summary>
public sealed record YamlBridgeOptions
{
    /// <summary>
    /// Maps the schema written in the YAML integration to the schema that exists in PostgreSQL. The CoffeeBeanery
    /// migrations create quoted, case-sensitive schemas ("Banking"); the YAML writes them in lower case.
    /// A schema that is not listed is used as written.
    /// </summary>
    public IReadOnlyDictionary<string, string> SchemaMap { get; init; } =
        new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

    /// <summary>Selected model versions, as for the other YAML compilers. Null selects the highest version of each model.</summary>
    public IReadOnlyDictionary<string, string>? SelectedVersions { get; init; }
}

/// <summary>
/// Turns a compiled YAML contract into the <see cref="MetadataRegistry"/> that the planner, SqlCompiler, mutation
/// compiler and GraphQL/MCP adapters execute. The YAML compilers in Foundgine.Runtime produce a semantic overlay and
/// integration metadata; nothing else reads the database bindings to build the structural metadata (entities, columns,
/// relationships) the SQL layer needs. This bridge does exactly that: no behavior, authorization or SQL of its own.
/// </summary>
public static class YamlMetadataBridge
{
    public static MetadataRegistry Build(FoundgineYamlCompilation compilation, YamlBridgeOptions? options = null)
    {
        ArgumentNullException.ThrowIfNull(compilation);
        options ??= new YamlBridgeOptions();

        var plan = FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation, options.SelectedVersions);
        var modelNodes = (compilation.Document["models"] as JsonArray ?? [])
            .OfType<JsonObject>()
            .ToDictionary(x => (Text(x["name"]), Text(x["version"])));

        var registry = new MetadataRegistry();
        var entityIds = new Dictionary<string, EntityId>(StringComparer.Ordinal);
        var columnByModel = new Dictionary<string, Dictionary<string, ColumnId>>(StringComparer.Ordinal);

        foreach (var binding in plan.Models)
        {
            var name = binding.Name;
            var database = binding.Database ?? throw new InvalidOperationException(
                $"YAML model '{name}@{binding.Version}' has no database integration; the benchmark cannot execute it.");
            var node = modelNodes[(name, binding.Version)];
            var storageName = StorageName(database, options);
            var entityId = EntityId.Create(name);
            entityIds[name] = entityId;

            var columns = new List<ColumnMetadata>();
            var fields = new List<FieldMetadata>();
            var columnIds = new Dictionary<string, ColumnId>(StringComparer.Ordinal);
            foreach (var property in (node["properties"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var propertyName = Text(property["name"]);
                // propertyMappings maps model property -> column; an unmapped property is not stored.
                if (!database.PropertyMappings.TryGetValue(propertyName, out var columnName)) continue;
                var columnId = ColumnId.Create(storageName, columnName);
                columnIds[propertyName] = columnId;
                columns.Add(new ColumnMetadata(columnId, columnName));
                var nullable = property["nullable"] is JsonValue flag && flag.TryGetValue<bool>(out var isNullable) && isNullable;
                fields.Add(new FieldMetadata(
                    FieldId.Create(name, propertyName),
                    propertyName,
                    ClrType(Text(property["type"]), nullable),
                    new ColumnReference(entityId, columnId)));
            }
            columnByModel[name] = columnIds;

            if (database.Key.Count != 1)
                throw new InvalidOperationException(
                    $"YAML model '{name}@{binding.Version}' declares a {database.Key.Count}-column key; the benchmark SQL layer needs exactly one.");
            if (!columnIds.TryGetValue(database.Key[0], out var keyColumn))
                throw new InvalidOperationException($"Key '{database.Key[0]}' of '{name}@{binding.Version}' is not a mapped property.");

            registry.Register(new EntityMetadata(
                entityId, name, columns, storageName, fields, new ColumnReference(entityId, keyColumn)));
            registry.Register(new ModelMetadata(ModelId.Create(name), name, entityId));
        }

        foreach (var binding in plan.Models)
        {
            var name = binding.Name;
            var relationships = ((modelNodes[(name, binding.Version)]["semantic"] as JsonObject)?["relationships"] as JsonArray ?? [])
                .OfType<JsonObject>();
            foreach (var relationship in relationships)
            {
                var relationshipName = Text(relationship["name"]);
                var targetName = TargetModelName(Text(relationship["target"]));
                var sourceProperty = Text(relationship["sourceProperty"]);
                var targetProperty = Text(relationship["targetProperty"]);
                if (!entityIds.TryGetValue(targetName, out var targetEntity))
                    throw new InvalidOperationException($"Relationship '{name}.{relationshipName}' targets unknown model '{targetName}'.");
                if (!columnByModel[name].TryGetValue(sourceProperty, out var sourceColumn))
                    throw new InvalidOperationException($"Relationship '{name}.{relationshipName}': '{sourceProperty}' is not a mapped property of {name}.");
                if (!columnByModel[targetName].TryGetValue(targetProperty, out var targetColumn))
                    throw new InvalidOperationException($"Relationship '{name}.{relationshipName}': '{targetProperty}' is not a mapped property of {targetName}.");

                registry.Register(new RelationshipMetadata(
                    RelationshipId.Create(name, relationshipName),
                    entityIds[name],
                    targetEntity,
                    relationshipName,
                    new ColumnReference(entityIds[name], sourceColumn),
                    new ColumnReference(targetEntity, targetColumn),
                    IsCollection: string.Equals(Text(relationship["cardinality"]), "many", StringComparison.Ordinal)));
            }
        }

        // The provider-neutral integration contract travels with the registry, as it does for the fluent model.
        registry.Register(FoundgineYamlIntegrationCompiler.CompileMetadata(compilation, options.SelectedVersions));
        return registry;
    }

    private static string StorageName(FoundgineYamlDatabaseBinding source, YamlBridgeOptions options)
    {
        if (string.IsNullOrWhiteSpace(source.Schema)) return source.Table;
        var schema = options.SchemaMap.TryGetValue(source.Schema, out var mapped) ? mapped : source.Schema;
        return schema + "." + source.Table;
    }

    // Targets are written "Name" or "Name@version"; the entity is identified by the model name.
    private static string TargetModelName(string target)
    {
        var at = target.IndexOf('@');
        var name = at < 0 ? target : target[..at];
        var dot = name.LastIndexOf('.');
        return dot < 0 ? name : name[(dot + 1)..];
    }

    private static Type ClrType(string type, bool nullable)
    {
        var clr = type switch
        {
            "string" => typeof(string),
            "boolean" => typeof(bool),
            "int32" => typeof(int),
            "int64" => typeof(long),
            "decimal" => typeof(decimal),
            "float32" => typeof(float),
            "float64" => typeof(double),
            "uuid" => typeof(Guid),
            "date" or "time" or "datetime" => typeof(DateTime),
            "binary" => typeof(byte[]),
            _ => throw new InvalidOperationException($"Unsupported YAML property type '{type}'.")
        };
        return nullable && clr.IsValueType ? typeof(Nullable<>).MakeGenericType(clr) : clr;
    }

    private static string Text(JsonNode? node) =>
        node is JsonValue value && value.TryGetValue<string>(out var text) && !string.IsNullOrWhiteSpace(text)
            ? text
            : throw new InvalidOperationException("A required YAML value is missing.");
}
