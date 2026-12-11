using System.Collections.Concurrent;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Providers.Storage.InMemory;
using Foundgine.Runtime;
using Foundgine.Workflow;
using Foundgine.Workflow.Runtime;
using Microsoft.Extensions.DependencyInjection;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.E2E.Tests;

/// <summary>
/// Compiled YAML workflow steps executed through the real Foundgine runtime (ReadIntent -> SemanticRequest ->
/// authorization -> planning -> provider), with the in-memory provider standing in for PostgreSQL.
/// </summary>
public sealed class CompiledSemanticWorkflowRuntimeBindingTests
{
    private static readonly EntityId Supplier = EntityId.Create("Supplier");
    private static readonly EntityId PurchaseOrder = EntityId.Create("PurchaseOrder");
    private static readonly FieldId SupplierId = FieldId.Create("Supplier", "Id");
    private static readonly FieldId SupplierName = FieldId.Create("Supplier", "Name");
    private static readonly FieldId SupplierCountry = FieldId.Create("Supplier", "Country");
    private static readonly FieldId OrderId = FieldId.Create("PurchaseOrder", "Id");
    private static readonly FieldId OrderSupplierId = FieldId.Create("PurchaseOrder", "SupplierId");
    private static readonly FieldId OrderExpected = FieldId.Create("PurchaseOrder", "ExpectedArrival");

    private const string Mapping = """
    {"entries":{"supplier-orders":{"description":"Supplier and its purchase orders.",
      "input":{"name":"supplier-orders-request","version":"1.0.0"},
      "requiredClaims":["supplychain.read"],
      "steps":[
        {"id":"supplier","operation":"read","model":"Foundgine.Samples.SupplyChain.Supplier@v1","integration":"supplier-v1-db",
         "adapter":"foundgine-postgresql","provider":"postgresql","capability":"query","select":["Country","Id","Name"],
         "joinFields":["Id"],"after":[],"requiredClaims":["supplychain.read"],"inputBindings":{"Name":"supplierName"}},
        {"id":"purchase-orders","operation":"read","model":"Foundgine.Samples.SupplyChain.PurchaseOrder@v1",
         "integration":"purchase-order-v1-db","adapter":"foundgine-postgresql","provider":"postgresql","capability":"query",
         "select":["ExpectedArrival","Id"],"joinFields":["Id","SupplierId"],"after":["supplier"],"requiredClaims":["supplychain.read"],
         "via":{"from":"supplier","relationship":"purchaseOrders","cardinality":"many","parentProperty":"Id","childProperty":"SupplierId"}}],
      "waves":[["supplier"],["purchase-orders"]]}}}
    """;

    private static readonly FoundgineWorkflowIntegrationBinding[] Bindings =
    [
        new("supplier-v1-db", "foundgine-postgresql", "postgresql"),
        new("purchase-order-v1-db", "foundgine-postgresql", "postgresql")
    ];

    [Fact]
    public async Task Compiled_steps_execute_through_the_foundgine_runtime_and_provider()
    {
        using var services = BuildServices(new Security());
        var executor = services.GetRequiredService<CompiledSemanticWorkflowExecutor>();

        var result = await executor.ExecuteAsync("supplier-orders", "ref-1",
            new SemanticWorkflowEvidenceReference("supplier-orders-request", "1.0.0"),
            new Dictionary<string, object?> { ["supplierName"] = "Northwind Components" });

        // The input binding became a semantic equality filter: only the named supplier is read.
        var supplier = Assert.Single(result.Steps["supplier"]);
        Assert.Equal(7, supplier["Id"]);
        Assert.Equal("Northwind Components", supplier["Name"]);
        Assert.Equal("NZ", supplier["Country"]);

        // Relationship keys became an IN filter on the child join field; rows carry the hidden join field and are
        // keyed by the names the compiled step declared, in identity order.
        var orders = result.Steps["purchase-orders"];
        Assert.Equal(new object?[] { 41, 42 }, orders.Select(x => x["Id"]).ToArray());
        Assert.All(orders, row => Assert.Equal(7, row["SupplierId"]));
        Assert.Equal(new[] { "ExpectedArrival", "Id", "SupplierId" }, orders[0].Keys.Order(StringComparer.Ordinal).ToArray());
    }

    [Fact]
    public async Task Child_step_is_skipped_when_the_parent_read_is_empty()
    {
        var security = new Security();
        using var services = BuildServices(security);
        var result = await services.GetRequiredService<CompiledSemanticWorkflowExecutor>().ExecuteAsync("supplier-orders", "ref-1",
            new SemanticWorkflowEvidenceReference("supplier-orders-request", "1.0.0"),
            new Dictionary<string, object?> { ["supplierName"] = "Nobody Ltd" });

        Assert.Empty(result.Steps["supplier"]);
        Assert.Empty(result.Steps["purchase-orders"]);
        Assert.Equal(new[] { "supplier" }, security.Resolved.ToArray());
    }

    [Fact]
    public async Task Unbound_integration_fails_closed_before_trust_is_resolved()
    {
        var security = new Security();
        var operations = new FoundgineSemanticWorkflowOperationExecutor([Bindings[0]], Resolver(), security);
        var step = Catalog().Get("supplier-orders").Steps.Single(x => x.Id == "purchase-orders");

        await Assert.ThrowsAsync<StitchingException>(() => operations.ExecuteAsync(
            new SemanticWorkflowOperationCall("supplier-orders", step, new Dictionary<string, object?>(),
                new Dictionary<string, object?>(), [7], "purchaseOrders") { SecurityContextReference = "ref-1" }));
        Assert.Empty(security.Resolved);
    }

    [Fact]
    public async Task Provider_mismatch_and_foreign_model_release_are_rejected()
    {
        var security = new Security();
        var plan = Catalog().Get("supplier-orders");
        var supplier = plan.Steps.Single(x => x.Id == "supplier");
        var input = new Dictionary<string, object?> { ["Name"] = "Northwind Components" };

        var wrongProvider = new FoundgineSemanticWorkflowOperationExecutor(
            [new FoundgineWorkflowIntegrationBinding("supplier-v1-db", "foundgine-postgresql", "sqlserver")], Resolver(), security);
        await Assert.ThrowsAsync<StitchingException>(() => wrongProvider.ExecuteAsync(Call(supplier, input)));

        var operations = new FoundgineSemanticWorkflowOperationExecutor(Bindings, Resolver(), security);
        await Assert.ThrowsAsync<StitchingException>(() => operations.ExecuteAsync(
            Call(supplier with { Model = "Foundgine.Samples.SupplyChain.Supplier@v2" }, input)));
        Assert.Empty(security.Resolved);
    }

    [Fact]
    public async Task Missing_or_unresolved_security_reference_is_denied()
    {
        var plan = Catalog().Get("supplier-orders");
        var supplier = plan.Steps.Single(x => x.Id == "supplier");
        var input = new Dictionary<string, object?> { ["Name"] = "Northwind Components" };
        var operations = new FoundgineSemanticWorkflowOperationExecutor(Bindings, Resolver(), new Security(deny: true));

        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => operations.ExecuteAsync(
            Call(supplier, input) with { SecurityContextReference = null }));
        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => operations.ExecuteAsync(Call(supplier, input)));
    }

    [Fact]
    public async Task Unsupported_operation_kinds_are_not_guessed()
    {
        var supplier = Catalog().Get("supplier-orders").Steps.Single(x => x.Id == "supplier");
        var operations = new FoundgineSemanticWorkflowOperationExecutor(Bindings, Resolver(), new Security());
        await Assert.ThrowsAsync<StitchingException>(() => operations.ExecuteAsync(
            Call(supplier with { Operation = "search", Capability = "search" }, new Dictionary<string, object?>())));
    }

    [Fact]
    public async Task Unknown_selected_field_is_rejected_before_execution()
    {
        var supplier = Catalog().Get("supplier-orders").Steps.Single(x => x.Id == "supplier");
        var operations = new FoundgineSemanticWorkflowOperationExecutor(Bindings, Resolver(), new Security());
        await Assert.ThrowsAsync<StitchingException>(() => operations.ExecuteAsync(
            Call(supplier with { Select = ["Id", "CreditLimit"] }, new Dictionary<string, object?> { ["Name"] = "x" })));
    }

    private static SemanticWorkflowOperationCall Call(SemanticWorkflowStep step, IReadOnlyDictionary<string, object?> filters) =>
        new("supplier-orders", step, new Dictionary<string, object?>(), filters, [], null) { SecurityContextReference = "ref-1" };

    private static CompiledSemanticWorkflowCatalog Catalog() => CompiledSemanticWorkflowCatalog.FromJson(Mapping);

    private static ServiceProvider BuildServices(Security security)
    {
        var (model, metadata, data) = Fixture();
        var services = new ServiceCollection();
        services.AddSingleton<IProviderPlanCompiler>(new InMemoryCompiler(metadata, data));
        services.AddSingleton<IExecutionProvider>(new InMemoryExecutionProvider(metadata, data));
        services.AddFoundgine(model);
        services.AddSingleton<IFoundgineWorkflowSecurityContextResolver>(security);
        services.AddSingleton<ISemanticWorkflowStepAuthorization, AllowSteps>();
        services.AddFoundgineCompiledWorkflows(Catalog(), Bindings, model, "v1");
        return services.BuildServiceProvider();
    }

    private static FoundgineSingleModelWorkflowEngineResolver Resolver()
    {
        var (model, metadata, data) = Fixture();
        var services = new ServiceCollection();
        services.AddSingleton<IProviderPlanCompiler>(new InMemoryCompiler(metadata, data));
        services.AddSingleton<IExecutionProvider>(new InMemoryExecutionProvider(metadata, data));
        services.AddFoundgine(model);
        return new FoundgineSingleModelWorkflowEngineResolver(
            services.BuildServiceProvider().GetRequiredService<IFoundgineExecutor>(), model, "v1");
    }

    private static (SemanticModel Model, MetadataRegistry Metadata, InMemoryDataSet Data) Fixture()
    {
        var model = new SemanticModelBuilder()
            .Entity(Supplier, "Supplier", e => e
                .Identity(SupplierId, "Id")
                .Field(SupplierName, "Name", typeof(string))
                .Field(SupplierCountry, "Country", typeof(string)))
            .Entity(PurchaseOrder, "PurchaseOrder", e => e
                .Identity(OrderId, "Id")
                .Field(OrderSupplierId, "SupplierId", typeof(int))
                .Field(OrderExpected, "ExpectedArrival", typeof(string)))
            .Build();

        var metadata = new MetadataRegistry();
        metadata.Register(Table(Supplier, "Supplier", 10, (SupplierId, "Id", typeof(int)), (SupplierName, "Name", typeof(string)),
            (SupplierCountry, "Country", typeof(string))));
        metadata.Register(Table(PurchaseOrder, "PurchaseOrder", 20, (OrderId, "Id", typeof(int)),
            (OrderSupplierId, "SupplierId", typeof(int)), (OrderExpected, "ExpectedArrival", typeof(string))));

        var data = new InMemoryDataSet()
            .Add(new InMemoryRow(Supplier, new Dictionary<FieldId, object?> { [SupplierId] = 7, [SupplierName] = "Northwind Components", [SupplierCountry] = "NZ" }))
            .Add(new InMemoryRow(Supplier, new Dictionary<FieldId, object?> { [SupplierId] = 8, [SupplierName] = "Contoso Metals", [SupplierCountry] = "AU" }))
            .Add(new InMemoryRow(PurchaseOrder, new Dictionary<FieldId, object?> { [OrderId] = 42, [OrderSupplierId] = 7, [OrderExpected] = "2026-12-20" }))
            .Add(new InMemoryRow(PurchaseOrder, new Dictionary<FieldId, object?> { [OrderId] = 41, [OrderSupplierId] = 7, [OrderExpected] = "2026-12-12" }))
            .Add(new InMemoryRow(PurchaseOrder, new Dictionary<FieldId, object?> { [OrderId] = 43, [OrderSupplierId] = 8, [OrderExpected] = "2026-12-30" }));
        return (model, metadata, data);
    }

    private static EntityMetadata Table(EntityId entity, string name, int firstColumn, params (FieldId Id, string Name, Type Type)[] fields)
    {
        var columns = fields.Select((f, i) => new ColumnMetadata(new ColumnId((ushort)(firstColumn + i)), f.Name)).ToArray();
        return new EntityMetadata(entity, name, columns,
            Fields: fields.Select((f, i) => new FieldMetadata(f.Id, f.Name, f.Type,
                new ColumnReference(entity, new ColumnId((ushort)(firstColumn + i))))).ToArray(),
            PrimaryKey: new ColumnReference(entity, new ColumnId((ushort)firstColumn)));
    }

    private sealed class Security(bool deny = false) : IFoundgineWorkflowSecurityContextResolver
    {
        public ConcurrentQueue<string> Resolved { get; } = new();

        public ValueTask<FoundgineWorkflowExecutionScope> ResolveAsync(string securityContextReference, string workflow,
            SemanticWorkflowStep step, CancellationToken cancellationToken = default)
        {
            if (deny) return ValueTask.FromResult<FoundgineWorkflowExecutionScope>(null!);
            Assert.Equal("ref-1", securityContextReference);
            Resolved.Enqueue(step.Id);
            return ValueTask.FromResult(new FoundgineWorkflowExecutionScope(null,
                new ExecutionContext(new Dictionary<string, object?> { ["tenant.id"] = 1 })));
        }
    }

    private sealed class AllowSteps : ISemanticWorkflowStepAuthorization
    {
        public Task AuthorizeAsync(string securityContextReference, string workflow, SemanticWorkflowStep step,
            CancellationToken cancellationToken = default) => Task.CompletedTask;
    }
}
