using Crm.Api.Domain;
using Foundgine.Core.Semantic.Metadata;
using Xunit;

namespace Crm.Api.Tests;

public sealed class CrmYamlConfigurationTests
{
    [Fact]
    public void Yaml_contract_is_composed_into_the_existing_crm_metadata_registry()
    {
        var integration = CrmSemantics.Metadata.GetIntegrationMetadata("CRM", "3.4.7");
        Assert.Equal(8, integration.DatabaseSources.Count);
        var model = SemanticModelDiscovery.FromMetadata(CrmSemantics.Metadata).Build();

        Assert.Equal(8, model.Entities.Count);
        var customer = model.Entities.Single(entity => entity.Name == "Customer");
        Assert.Equal(90, customer.EffectiveAliases.Single(alias => alias.Name == "Account").Weight);
        Assert.Equal(85, customer.EffectiveAliases.Single(alias => alias.Name == "Client").Weight);
        Assert.Contains(customer.Relationships, relationship => relationship.Name == "contacts");
        Assert.Contains(customer.Relationships, relationship => relationship.Name == "integrationMappings");
        Assert.Contains(model.Entities.Single(entity => entity.Name == "Quote").Relationships,
            relationship => relationship.Name == "lines");
        Assert.Contains(model.Entities.Single(entity => entity.Name == "ReturnRequest").Relationships,
            relationship => relationship.Name == "lines");
    }
}
