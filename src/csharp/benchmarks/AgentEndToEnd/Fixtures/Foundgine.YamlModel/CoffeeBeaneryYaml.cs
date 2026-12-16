using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Configuration;

namespace Foundgine.Benchmarks.YamlModel;

/// <summary>
/// The CoffeeBeanery contract of the benchmarks, taken from codegen/input/coffee-beanery. It replaces the hand-written
/// CoffeeBeaneryModel classes: entities, fields, relationships and tables the Foundgine arm exposes come from the YAML.
/// </summary>
public static class CoffeeBeaneryYaml
{
    private const string ResourcePrefix = "Foundgine.Benchmarks.YamlModel.coffee-beanery/";
    private const string RootFile = "foundgine.root.yaml";

    /// <summary>YAML relationship names (Customer -> bankingRelationships -> contracts -> transactions).</summary>
    public const string CustomerToRelationships = "bankingRelationships";
    public const string RelationshipToContracts = "contracts";
    public const string ContractToTransactions = "transactions";

    /// <summary>The EF migrations create these schemas quoted and capitalised; the YAML writes them in lower case.</summary>
    public static readonly IReadOnlyDictionary<string, string> PhysicalSchemas =
        new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        {
            ["banking"] = "Banking",
            ["lending"] = "Lending",
            ["accounting"] = "Accounting",
        };

    public static FoundgineYamlCompilation Load() =>
        FoundgineYamlConfigurationCompiler.CompileEmbedded(typeof(CoffeeBeaneryYaml).Assembly, ResourcePrefix, RootFile);

    public static MetadataRegistry BuildRegistry(FoundgineYamlCompilation? compilation = null) =>
        YamlMetadataBridge.Build(compilation ?? Load(), new YamlBridgeOptions { SchemaMap = PhysicalSchemas });

    /// <summary>
    /// The harnesses compare execution, not tenant authorization, so the policy stays the unrestricted one it always
    /// was; the YAML declares no authorization for this sample.
    /// </summary>
    public static AllowAllSemanticAuthorizationPolicy CreatePolicy() => new();
}
