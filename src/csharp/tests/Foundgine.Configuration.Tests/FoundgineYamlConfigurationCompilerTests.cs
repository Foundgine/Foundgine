using System.IO;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Runtime.Configuration;
using Foundgine.Runtime.Semantics;
using Xunit;

namespace Foundgine.Configuration.Tests;

public sealed class FoundgineYamlConfigurationCompilerTests
{
    [Theory]
    [InlineData("valid/customer-integration.yaml")]
    [InlineData("valid/db-entity.yaml")]
    [InlineData("valid/db-storage.yaml")]
    [InlineData("valid/api-entity.yaml")]
    [InlineData("valid/api-endpoints.yaml")]
    [InlineData("valid/services.yaml")]
    [InlineData("valid/versioned-customer.yaml")]
    public void AcceptsSharedValidFixtures(string fixture) =>
        Assert.NotNull(FoundgineYamlConfigurationCompiler.Compile(Read(fixture)));

    [Theory]
    [InlineData("invalid/conflicting-source.yaml")]
    [InlineData("invalid/duplicate-integration-id.yaml")]
    [InlineData("invalid/duplicate-version.yaml")]
    [InlineData("invalid/invalid-hook.yaml")]
    [InlineData("invalid/invalid-db-storage.yaml")]
    [InlineData("invalid/invalid-mapping.yaml")]
    [InlineData("invalid/kind-payload-mismatch.yaml")]
    [InlineData("invalid/missing-api-base-url-ref.yaml")]
    [InlineData("invalid/missing-authentication.yaml")]
    [InlineData("invalid/missing-service.yaml")]
    [InlineData("invalid/model-without-integration.yaml")]
    [InlineData("invalid/secret-inline.yaml")]
    [InlineData("invalid/unknown-db-storage-facet.yaml")]
    [InlineData("invalid/unknown-field.yaml")]
    [InlineData("invalid/unknown-model-ref.yaml")]
    [InlineData("invalid/unknown-operation-policy.yaml")]
    public void RejectsSharedInvalidFixtures(string fixture) =>
        Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlConfigurationCompiler.Compile(Read(fixture)));

    [Theory]
    [InlineData("valid/customer-integration.yaml", "5d274e25c10cbdd2784cad3e1d56e632a17cc3a05cc6d72975d47919533e98bb")]
    [InlineData("valid/db-entity.yaml", "26b12165f80eaf6272b69be645accdbf76c630b5f276e8e0a40aec479353fc5a")]
    [InlineData("valid/db-storage.yaml", "af4039c0c569417a405b9abda6b15e956ce36add3bfd00410a25a346d40a1952")]
    [InlineData("valid/api-entity.yaml", "da6a37978810791ee70a693f90254d5f8230f83d974f16684adf475c7daaecb9")]
    [InlineData("valid/api-endpoints.yaml", "8eed53033b90fdaac605a04f89a7d8d4593b36947e3375fe9afd468d6c140241")]
    [InlineData("valid/services.yaml", "4a9c273570a0825aec6e6686eb853fa02fcf34d09a20ec816b724333041e557c")]
    [InlineData("valid/versioned-customer.yaml", "66ac08d464016e0cfa41749654f205c9a88ff2d025b55af447cc8f805e08d4ff")]
    public void ProducesSharedCanonicalFingerprints(string fixture, string expected) =>
        Assert.Equal(expected, FoundgineYamlConfigurationCompiler.Compile(Read(fixture)).Fingerprint);

    [Fact]
    public void FederationCompilerResolvesDomainOwnershipIdentityAnchorsAndRelationships()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/federation.yaml"));
        var plan = FoundgineYamlFederationCompiler.Compile(compilation);
        Assert.Equal(2, plan.Domains.Count);
        Assert.Single(plan.Identities);
        Assert.Equal(2, plan.Identities[0].Anchors.Count);
        Assert.Equal("BillingAccount", Assert.Single(plan.Relationships).Model);
        Assert.Equal("customer-health", Assert.Single(plan.Workflows).Name);
        Assert.Equal(2, plan.Workflows[0].OutputFields.Count);
        Assert.Equal(2, plan.Workflows[0].IdentityAnchors!.Count);
        Assert.Contains(plan.Workflows[0].IdentityAnchors!, anchor => anchor.Domain == "finance" && anchor.Property == "CustomerNumber");
        Assert.Equal(compilation.Fingerprint, plan.ConfigurationFingerprint);
    }

    [Fact]
    public void FederationExecutionPlanReusesExistingIntegrationBindings()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/federation.yaml"));
        var plan = FoundgineYamlFederationCompiler.CompileExecutionPlan(compilation);
        var finance = Assert.Single(plan.Domains, x => x.Id == "finance");
        var billing = Assert.Single(finance.Models);
        Assert.Equal("BillingAccount", billing.Name);
        Assert.Equal("db", billing.SourceKind);
        Assert.Single(plan.Integrations.DatabaseSources, x => x.ModelName == "BillingAccount");
    }

    [Fact]
    public void FederationCompilerRejectsAnAnchorToAnUnownedModel()
    {
        var yaml = Read("valid/federation.yaml").Replace("domain: finance, model: BillingAccount", "domain: crm, model: BillingAccount");
        var error = Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlConfigurationCompiler.Compile(yaml));
        Assert.Contains("does not match declared model ownership", string.Join(" ", error.Errors));
    }

    [Fact]
    public void CanonicalFingerprintIgnoresYamlKeyOrderAndComments()
    {
        const string first = "schemaVersion: 1\ndomain: {name: Demo, namespace: Example.Demo, version: v1}\nmodels:\n  - name: Customer\n    version: v1\n    properties: [{name: Id, type: uuid}]\nintegrations:\n  - {id: customer-v1-db, kind: db, model: Customer@v1, db: {connectionRef: customer-db, table: customer}}\n";
        const string second = "# order and comments are not semantic\nintegrations:\n  - model: Customer@v1\n    db: {table: customer, connectionRef: customer-db}\n    kind: db\n    id: customer-v1-db\nmodels:\n  - properties: [{type: uuid, name: Id, nullable: false}]\n    contractVersion: v1\n    version: v1\n    name: Customer\ndomain: {version: v1, namespace: Example.Demo, name: Demo}\nschemaVersion: 1\n";
        Assert.Equal(
            FoundgineYamlConfigurationCompiler.Compile(first).Fingerprint,
            FoundgineYamlConfigurationCompiler.Compile(second).Fingerprint);
    }

    [Fact]
    public void RejectsMultipleYamlDocuments() =>
        Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlConfigurationCompiler.Compile("schemaVersion: 1\n---\nschemaVersion: 1\n"));

    [Fact]
    public void RejectsDuplicateYamlMappingKeys() =>
        Assert.ThrowsAny<Exception>(() => FoundgineYamlConfigurationCompiler.Compile("schemaVersion: 1\nschemaVersion: 1\n"));

    [Fact]
    public void ActivationPlanRequiresExplicitVersionWhenLogicalModelHasMultipleVersions()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/versioned-customer.yaml"));
        var error = Assert.Throws<FoundgineYamlConfigurationException>(() =>
            FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation));
        Assert.Contains("select one explicitly", string.Join(" ", error.Errors));
    }

    [Theory]
    [InlineData("v1", "crm-legacy", "get-customer-v1")]
    [InlineData("v2", "crm-next", "get-customer-v2")]
    [InlineData("v3", null, null)]
    public void ActivationPlanSelectsTheRequestedSourceVersion(string version, string? expectedDomain, string? expectedEndpoint)
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/versioned-customer.yaml"));
        var plan = FoundgineYamlConfigurationCompiler.CreateActivationPlan(
            compilation, new Dictionary<string, string> { ["Customer"] = version });
        var customer = Assert.Single(plan.Models);
        Assert.Equal(version, customer.Version);
        if (expectedDomain is null)
        {
            Assert.NotNull(customer.Database);
            Assert.Null(customer.Api);
        }
        else
        {
            Assert.Equal(expectedDomain, customer.Api!.DomainRef);
            Assert.Contains(expectedEndpoint, customer.Api.EndpointRefs);
            Assert.Null(customer.Database);
        }
    }

    [Fact]
    public void ActivationPlanCarriesHostOwnedRequirementsWithoutCredentials()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var plan = FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation);
        Assert.Equal("CustomerManagement", plan.DomainName);
        Assert.Equal("customer-enrichment", Assert.Single(plan.Services).Id);
        Assert.Equal("secrets/crm-oauth", Assert.Single(plan.Authentication).CredentialRef);
        Assert.Contains(plan.Endpoints, x => x.Id == "get-customer");
        var hook = Assert.Single(plan.Hooks);
        Assert.Equal("enrichment-hook", hook.Id);
        Assert.Equal("customer-enrichment", hook.ServiceRef);
    }


    [Fact]
    public void HostBindingsRequireExactHostOwnedServicesAuthenticationEndpointsAndHooks()
    {
        var plan = FoundgineYamlConfigurationCompiler.CreateActivationPlan(
            FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml")));
        var resolutions = 0;
        var host = new FoundgineYamlHostBindings()
            .RegisterService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v1", () => { resolutions++; return new object(); })
            .RegisterAuthentication("crm-oauth", "oauth2", "secrets/crm-oauth")
            .RegisterEndpoint("crm", "get-customer")
            .RegisterEndpoint("crm", "create-customer")
            .RegisterHook("enrichment-hook");
        host.Validate(plan);
        Assert.Equal(0, resolutions);
        Assert.NotNull(host.ResolveService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v1"));
        Assert.Equal(1, resolutions);
        Assert.Throws<FoundgineYamlConfigurationException>(() => new FoundgineYamlHostBindings().Validate(plan));
        Assert.Throws<FoundgineYamlConfigurationException>(() => new FoundgineYamlHostBindings()
            .RegisterService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v2").Validate(plan));
    }

    [Fact]
    public void IntegrationOnlyPropertiesDoNotBecomeSemanticFieldOverlays()
    {
        var yaml = """
            schemaVersion: 1
            domain: { name: IntegrationOnly, namespace: Example.IntegrationOnly, version: v1 }
            models:
              - name: Customer
                version: v1
                properties:
                  - { name: Id, type: uuid, classification: identifier }
                  - { name: ExternalId, type: uuid, semantic: false }
            integrations:
              - { id: customer-v1-db, kind: db, model: 'Customer@v1', db: { connectionRef: customers, table: customers } }
            """;
        var compilation = FoundgineYamlConfigurationCompiler.Compile(yaml);
        var model = FoundgineYamlSemanticModelCompiler.Compile(compilation);

        Assert.Equal("Id", Assert.Single(Assert.Single(model.Entities).Fields).Name);
    }

    [Fact]
    public void RejectsWeightedAliasesOutsideTheEvidenceRange()
    {
        var yaml = """
            schemaVersion: 1
            domain: { name: AliasWeights, namespace: Example.AliasWeights, version: v1 }
            models:
              - name: Customer
                version: v1
                properties: [{ name: Id, type: uuid }]
                semantic:
                  aliasWeights: { Client: 0 }
            integrations:
              - { id: customer-v1-db, kind: db, model: 'Customer@v1', db: { connectionRef: customers, table: customers } }
            """;

        Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlConfigurationCompiler.Compile(yaml));
    }

    [Fact]
    public void SemanticModelCompilerMaterializesTheSelectedYamlContract()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var model = FoundgineYamlSemanticModelCompiler.Compile(compilation);
        Assert.True(model.IsFrozen);
        Assert.Equal("v1", model.VersionLabel);
        Assert.Equal(2, model.Entities.Count);
        var customer = Assert.Single(model.Entities, x => x.Name == "Customer");
        Assert.Contains(customer.EffectiveAliases, x => x.Name == "Client");
        Assert.Contains(customer.Relationships, x => x.Name == "Orders" && model.Get(x.Target).Name == "Order");
        Assert.True(customer.Fields.Single(x => x.Name == "Email").IsNullable);
        Assert.Equal("personal", customer.Fields.Single(x => x.Name == "Email").Classification);
        var reclassified = FoundgineYamlConfigurationCompiler.Compile(
            Read("valid/customer-integration.yaml").Replace("classification: personal", "classification: internal"));
        Assert.NotEqual(model.ContractFingerprint, FoundgineYamlSemanticModelCompiler.Compile(reclassified).ContractFingerprint);
    }

    [Fact]
    public void SemanticModelCompilerMaterializesYamlFieldAliasesCapabilitiesAndConstraints()
    {
        var yaml = """
            schemaVersion: 1
            domain: { name: ProductContract, namespace: Example.Product, version: v2 }
            models:
              - name: Product
                version: v2
                properties:
                  - { name: Id, type: int32, classification: identifier }
                  - name: Sku
                    type: string
                    required: true
                    aliases: [PartNumber]
                    constraints:
                      - { kind: pattern, value: '^[A-Z0-9-]{3,64}$' }
                  - name: SafetyStock
                    type: decimal
                    capabilities: [Filterable, Sortable, Selectable, Aggregatable, Writable]
                    constraints:
                      - { kind: range, minimum: 0, maximum: 100000 }
                semantic: { aliases: [Goods] }
            integrations:
              - { id: product-v2-db, kind: db, model: 'Product@v2', db: { connectionRef: products, table: products } }
            """;
        var model = FoundgineYamlSemanticModelCompiler.Compile(FoundgineYamlConfigurationCompiler.Compile(yaml));
        var product = Assert.Single(model.Entities);
        var sku = product.Fields.Single(x => x.Name == "Sku");
        Assert.False(sku.IsNullable);
        Assert.Contains(sku.EffectiveAliases, x => x.Name == "PartNumber");
        Assert.Contains(sku.EffectiveConstraints, x => x.Kind == SemanticConstraintKind.Pattern && x.Value == "^[A-Z0-9-]{3,64}$");
        var safetyStock = product.Fields.Single(x => x.Name == "SafetyStock");
        Assert.Equal(SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable, safetyStock.Capabilities);
        Assert.Contains(safetyStock.EffectiveConstraints, x => x.Kind == SemanticConstraintKind.Range && x.Minimum == 0m && x.Maximum == 100000m);
    }

    [Fact]
    public void SemanticModelCompilerAcceptsHostOwnedClrIdentityTypes()
    {
        var yaml = """
            schemaVersion: 1
            domain: { name: HostTypes, namespace: Example.HostTypes, version: v1 }
            models:
              - name: Customer
                version: v1
                properties:
                  - name: Id
                    type: uuid
            integrations:
              - { id: customer-v1-db, kind: db, model: 'Customer@v1', db: { connectionRef: customers, table: customers } }
            """;
        var compilation = FoundgineYamlConfigurationCompiler.Compile(yaml);
        var model = FoundgineYamlSemanticModelCompiler.Compile(compilation, null,
            new Dictionary<string, Type> { ["Customer.Id"] = typeof(CustomerKey) });

        Assert.Equal(typeof(CustomerKey), model.Entities.Single().Fields.Single().ClrType);
    }

    private readonly record struct CustomerKey(Guid Value);

    [Fact]
    public void SemanticModelCompilerRequiresExplicitVersionForVersionedEntity()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/versioned-customer.yaml"));
        Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlSemanticModelCompiler.Compile(compilation));
        var model = FoundgineYamlSemanticModelCompiler.Compile(compilation,
            new Dictionary<string, string> { ["Customer"] = "v2" });
        Assert.Equal("ExternalId", model.Entities.Single().Fields.Single(x => x.Name == "ExternalId").Name);
    }

    [Fact]
    public void SemanticModelCompilerUsesExistingMetadataOverlayAndModelCatalog()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var registry = new MetadataRegistry();
        var overlay = FoundgineYamlSemanticModelCompiler.RegisterSemanticOverlay(compilation, registry);
        Assert.Same(overlay, Assert.Single(registry.SemanticOverlays));
        var discovered = registry.FromMetadata().Build();
        Assert.Equal(2, discovered.Entities.Count);
        Assert.Equal("personal", discovered.Entities.Single(x => x.Name == "Customer").Fields.Single(x => x.Name == "Email").Classification);
        var catalog = FoundgineYamlSemanticModelCompiler.CreateModelCatalog(compilation);
        Assert.Equal("v1", catalog.DefaultLabel);
        Assert.True(catalog.GetDefault().Model.IsFrozen);
    }

    [Fact]
    public void IntegrationCompilerProducesSelectedDatabaseAndHttpDescriptors()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var plan = FoundgineYamlIntegrationCompiler.Compile(compilation);

        var database = Assert.Single(plan.DatabaseSources);
        Assert.Equal("Order", database.ModelName);
        Assert.Equal("erp-postgres", database.ConnectionRef);
        Assert.Equal("sales", database.Schema);
        Assert.Equal("orders", database.Table);
        Assert.Equal("customer_id", database.PropertyMappings["CustomerId"]);

        var api = Assert.Single(plan.ApiDomains);
        Assert.Equal("crm", api.Id);
        Assert.Equal("config:crm.base-url", api.BaseUrlRef);
        Assert.Equal("crm-oauth", api.AuthenticationRef);
        Assert.Contains(api.Endpoints, x => x.Id == "get-customer" && x.Method == "GET");
        Assert.Contains(api.Endpoints, x => x.Id == "create-customer" && x.Method == "POST");

        Assert.Contains(plan.Operations, x => x.ModelName == "Customer" && x.Id == "GetCustomer"
            && x.EndpointRef == "get-customer" && x.RequiredClaims.Contains("customers.read"));
        Assert.Contains(plan.Operations, x => x.ModelName == "Customer" && x.Id == "EnrichCustomer"
            && x.HookRefs.Contains("enrichment-hook"));
        Assert.Equal(compilation.Fingerprint, plan.ConfigurationFingerprint);
    }

    [Fact]
    public void IntegrationCompilerRegistersProviderNeutralMetadataInTheExistingRegistry()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var registry = new MetadataRegistry();
        var metadata = FoundgineYamlIntegrationCompiler.RegisterMetadata(compilation, registry);

        Assert.Same(metadata, registry.GetIntegrationMetadata("CustomerManagement", "v1"));
        Assert.Equal(compilation.Fingerprint, metadata.ConfigurationFingerprint);
        Assert.Single(metadata.DatabaseSources);
        Assert.Single(metadata.ApiSources);
        Assert.Single(metadata.ApiDomains);
        Assert.Equal(2, metadata.Operations.Count);
        Assert.Equal("customers.read", metadata.Operations.Single(x => x.Id == "GetCustomer").RequiredClaims.Single());
        Assert.Throws<InvalidOperationException>(() => FoundgineYamlIntegrationCompiler.RegisterMetadata(compilation, registry));
    }

    [Fact]
    public void IntegrationCompilerValidatesAndRegistersMappingsFailClosed()
    {
        var yaml = Read("valid/customer-integration.yaml").Replace("extensions:\n", "mappings:\n  - id: customer-name\n    kind: property\n    source: crm.Customer.fullName\n    target: Customer.Name\n    required: true\n  - id: customer-response\n    kind: response\n    source: crm.Customer\n    target: Customer\n\nextensions:\n");
        var compilation = FoundgineYamlConfigurationCompiler.Compile(yaml);
        var registry = new MetadataRegistry();
        var metadata = FoundgineYamlIntegrationCompiler.RegisterMetadata(compilation, registry);
        Assert.Equal(2, metadata.Mappings.Count);
        Assert.Equal("Customer.Name", metadata.Mappings.Single(x => x.Id == "customer-name").Target);
        Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlIntegrationCompiler.Compile(
            FoundgineYamlConfigurationCompiler.Compile(yaml.Replace("target: Customer\n", "target: Customer.Name\n", StringComparison.Ordinal))));
    }

    private sealed class LowerCase : IFoundgineYamlTransformation
    {
        public object? Transform(object? value, string mappingId) => (value as string)?.ToLowerInvariant();
    }

    private static MetadataRegistry RegisterWithTransformMappings(out IntegrationMetadata metadata)
    {
        var yaml = Read("valid/customer-integration.yaml")
            .Replace("\nservices:\n", "\nservices:\n- id: lower-case\n  kind: transformation\n  contract: Text\n  contractVersion: v1\n", StringComparison.Ordinal)
            .Replace("extensions:\n", "mappings:\n  - id: customer-name\n    kind: response\n    source: crm.Customer.fullName\n    target: Customer.Name\n    required: true\n  - id: customer-email\n    kind: response\n    source: crm.Customer.mail\n    target: Customer.Email\n    transformRef: lower-case\n  - id: customer-id-request\n    kind: request\n    source: Customer.Id\n    target: crm.customerId\n\nextensions:\n", StringComparison.Ordinal);
        var registry = new MetadataRegistry();
        metadata = FoundgineYamlIntegrationCompiler.RegisterMetadata(FoundgineYamlConfigurationCompiler.Compile(yaml), registry);
        return registry;
    }

    [Fact]
    public void MappingProjectorProjectsResponsesAndBuildsRequestsFailClosed()
    {
        RegisterWithTransformMappings(out var metadata);
        var projector = new FoundgineYamlMappingProjector(metadata, id => id == "lower-case" ? new LowerCase() : null);
        var projected = projector.ProjectResponse("Customer", "v1", new Dictionary<string, object?>
        {
            ["Id"] = "3F2504E0-4F89-11D3-9A0C-0305E82C3301", ["fullName"] = "Ada Lovelace", ["mail"] = "ADA@EXAMPLE.COM"
        });
        Assert.Equal("Ada Lovelace", projected["Name"]);
        Assert.Equal("ada@example.com", projected["Email"]);
        Assert.Equal(Guid.Parse("3f2504e0-4f89-11d3-9a0c-0305e82c3301"), projected["Id"]);

        Assert.Throws<FoundgineYamlConversionException>(() => projector.ProjectResponse("Customer", "v1",
            new Dictionary<string, object?> { ["Id"] = "3F2504E0-4F89-11D3-9A0C-0305E82C3301", ["mail"] = "x@example.com" }));
        Assert.Throws<InvalidOperationException>(() => new FoundgineYamlMappingProjector(metadata, _ => null));

        var request = projector.BuildRequest(new Dictionary<string, object?> { ["Id"] = "abc" });
        Assert.Equal("abc", request["customerId"]);
    }

    [Fact]
    public void IntegrationValidatorRejectsMismatchedAndNonJoinableRelationshipKeys()
    {
        var yaml = Read("valid/customer-integration.yaml");
        Assert.Equal("uuid", FoundgineYamlIntegrationCompiler.RegisterMetadata(
            FoundgineYamlConfigurationCompiler.Compile(yaml), new MetadataRegistry())
            .Models.Single(x => x.Name == "Order").Properties.Single(x => x.Name == "CustomerId").Type);

        const string key = "  - name: CustomerId\n    type: uuid";
        Assert.Contains(key, yaml, StringComparison.Ordinal);
        var mismatched = yaml.Replace(key, "  - name: CustomerId\n    type: string", StringComparison.Ordinal);
        var mismatch = Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlIntegrationCompiler.RegisterMetadata(
            FoundgineYamlConfigurationCompiler.Compile(mismatched), new MetadataRegistry()));
        Assert.Contains(mismatch.Errors, x => x.Contains("incompatible key types", StringComparison.Ordinal));

        var decimalKey = yaml.Replace(key, "  - name: CustomerId\n    type: decimal", StringComparison.Ordinal);
        var nonJoinable = Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlIntegrationCompiler.RegisterMetadata(
            FoundgineYamlConfigurationCompiler.Compile(decimalKey), new MetadataRegistry()));
        Assert.Contains(nonJoinable.Errors, x => x.Contains("join keys must be", StringComparison.Ordinal));
    }

    [Theory]
    [InlineData("v1", "api", "crm-legacy")]
    [InlineData("v2", "api", "crm-next")]
    [InlineData("v3", "db", null)]
    public void IntegrationCompilerHonorsExplicitEntityVersionSelection(string version, string classification, string? apiDomain)
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/versioned-customer.yaml"));
        var plan = FoundgineYamlIntegrationCompiler.Compile(compilation,
            new Dictionary<string, string> { ["Customer"] = version });
        if (classification == "db")
        {
            Assert.Single(plan.DatabaseSources);
            Assert.Empty(plan.ApiDomains);
        }
        else
        {
            Assert.Empty(plan.DatabaseSources);
            Assert.Equal(apiDomain, Assert.Single(plan.ApiDomains).Id);
        }
    }


    [Fact]
    public async Task OperationExecutorAuthorizesBeforeDispatchAndReturnsUnifiedExecutionResult()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var registry = new MetadataRegistry();
        FoundgineYamlIntegrationCompiler.RegisterMetadata(compilation, registry);
        var handler = new TestYamlOperationHandler();
        var executor = new FoundgineYamlOperationExecutor(registry, new TestYamlOperationAuthorizer(true),
            new Dictionary<string, Func<IFoundgineYamlOperationHandler>> { ["GetCustomer"] = () => handler });

        var result = await executor.ExecuteAsync(new FoundgineYamlOperationRequest(
            "CustomerManagement", "v1", "Customer", "v1", "GetCustomer", new { id = "c-1" }, null));

        Assert.NotNull(result);
        Assert.Equal(1, handler.Calls);
    }

    [Fact]
    public async Task OperationExecutorDoesNotDispatchWhenAuthorizationDenies()
    {
        var compilation = FoundgineYamlConfigurationCompiler.Compile(Read("valid/customer-integration.yaml"));
        var registry = new MetadataRegistry();
        FoundgineYamlIntegrationCompiler.RegisterMetadata(compilation, registry);
        var handler = new TestYamlOperationHandler();
        var executor = new FoundgineYamlOperationExecutor(registry, new TestYamlOperationAuthorizer(false),
            new Dictionary<string, Func<IFoundgineYamlOperationHandler>> { ["GetCustomer"] = () => handler });

        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => executor.ExecuteAsync(new FoundgineYamlOperationRequest(
            "CustomerManagement", "v1", "Customer", "v1", "GetCustomer", new { id = "c-1" }, null)));
        Assert.Equal(0, handler.Calls);
    }

    private sealed class TestYamlOperationAuthorizer(bool allowed) : IFoundgineYamlOperationAuthorizer
    {
        public ValueTask<bool> AuthorizeAsync(IntegrationOperationMetadata operation, SecurityExecutionContext? caller,
            CancellationToken cancellationToken) => ValueTask.FromResult(allowed);
    }

    private sealed class TestYamlOperationHandler : IFoundgineYamlOperationHandler
    {
        public int Calls { get; private set; }
        public Task<ExecutionResult> ExecuteAsync(FoundgineYamlOperationRequest request, IntegrationMetadata integration,
            IntegrationOperationMetadata operation, CancellationToken cancellationToken)
        {
            Calls++;
            return Task.FromResult(new ExecutionResult(Array.Empty<ExecutionRow>()));
        }
    }

    private static string Read(string fixture) =>
        File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "configuration", fixture));
}
