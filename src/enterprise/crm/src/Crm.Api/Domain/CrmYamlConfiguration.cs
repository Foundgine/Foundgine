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
        // Root file plus its include list (assets, models, integrations), all embedded under one logical-name prefix.
        var compilation = FoundgineYamlConfigurationCompiler.CompileEmbedded(
            typeof(CrmYamlConfiguration).Assembly, "Crm.Api.Configuration.", "crm.yaml");
        var integration = FoundgineYamlIntegrationCompiler.CompileMetadata(compilation);
        var semantic = FoundgineYamlSemanticModelCompiler.Compile(compilation);
        return new CrmYamlContract(semantic, integration);
    }
}
