using System.Reflection;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;

namespace Crm.Api.Domain;

/// <summary>Loads the CRM semantic contract and SQL Server source declarations from YAML.</summary>
internal sealed record CrmYamlContract(SemanticModel SemanticModel, IntegrationMetadata IntegrationMetadata);

internal static class CrmYamlConfiguration
{
    public static CrmYamlContract Compile()
    {
        var assembly = typeof(CrmYamlConfiguration).Assembly;
        var resource = assembly.GetManifestResourceNames().Single(name => name.EndsWith("Configuration.crm.yaml", StringComparison.Ordinal));
        using var stream = assembly.GetManifestResourceStream(resource)
            ?? throw new InvalidOperationException($"Embedded YAML resource '{resource}' is missing.");
        using var reader = new StreamReader(stream);
        var compilation = FoundgineYamlConfigurationCompiler.Compile(reader.ReadToEnd());
        var integration = FoundgineYamlIntegrationCompiler.CompileMetadata(compilation);
        var semantic = FoundgineYamlSemanticModelCompiler.Compile(compilation);
        return new CrmYamlContract(semantic, integration);
    }
}
