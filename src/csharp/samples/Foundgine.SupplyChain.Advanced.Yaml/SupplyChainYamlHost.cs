using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Foundgine.Runtime.Semantics;

namespace Foundgine.SupplyChain.Advanced.Yaml;

/// <summary>Everything the YAML contract compiles to, for one selected Product contract version.</summary>
public sealed record SupplyChainYamlContract(
    FoundgineYamlCompilation Compilation,
    FoundgineYamlActivationPlan Activation,
    FoundgineYamlIntegrationPlan Integration,
    SemanticModel SemanticModel,
    IntegrationMetadata IntegrationMetadata);

/// <summary>
/// The whole host of the YAML sample. It holds no semantic configuration: it loads the embedded YAML, asks the
/// existing Foundgine compilers to materialize it, and registers the results in the ordinary MetadataRegistry.
/// </summary>
public static class SupplyChainYamlHost
{
    private const string ResourcePrefix = "Foundgine.SupplyChain.Advanced.Yaml.Configuration.";
    private const string RootFile = "supply-chain-yaml.yaml";

    /// <summary>Parses, validates and fingerprints the embedded YAML contract.</summary>
    public static FoundgineYamlCompilation Load() =>
        FoundgineYamlConfigurationCompiler.CompileEmbedded(typeof(SupplyChainYamlHost).Assembly, ResourcePrefix, RootFile);

    /// <summary>Compiles the contract with the given Product version (1 or 2). Selection is explicit; there is no fallback.</summary>
    public static SupplyChainYamlContract Compile(int productVersion = 1)
    {
        var selected = Select(productVersion);
        var compilation = Load();
        return new SupplyChainYamlContract(
            compilation,
            FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation, selected),
            FoundgineYamlIntegrationCompiler.Compile(compilation, selected),
            FoundgineYamlSemanticModelCompiler.Compile(compilation, selected),
            FoundgineYamlIntegrationCompiler.CompileMetadata(compilation, selected));
    }

    /// <summary>A MetadataRegistry carrying the YAML semantic overlay and integration metadata.</summary>
    public static MetadataRegistry BuildRegistry(int productVersion = 1)
    {
        var selected = Select(productVersion);
        var compilation = Load();
        var registry = new MetadataRegistry();
        FoundgineYamlSemanticModelCompiler.RegisterSemanticOverlay(compilation, registry, selected);
        FoundgineYamlIntegrationCompiler.RegisterMetadata(compilation, registry, selected);
        return registry;
    }

    /// <summary>The one-release model catalog labelled with the YAML domain version.</summary>
    public static FoundgineModelCatalog CreateCatalog(int productVersion = 1) =>
        FoundgineYamlSemanticModelCompiler.CreateModelCatalog(Load(), Select(productVersion));

    private static Dictionary<string, string> Select(int productVersion)
    {
        if (productVersion is not (1 or 2))
            throw new ArgumentOutOfRangeException(nameof(productVersion), productVersion, "Supported Product contract versions are 1 and 2.");
        return new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) { ["Product"] = $"v{productVersion}" };
    }
}
