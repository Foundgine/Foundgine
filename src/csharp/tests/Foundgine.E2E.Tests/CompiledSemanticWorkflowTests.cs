using Foundgine.Workflow;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class CompiledSemanticWorkflowTests
{
    private static readonly string MappingPath = Path.Combine(AppContext.BaseDirectory, "workflow-mappings.v1.json");

    [Fact]
    public async Task GeneratedWorkflowExecutesBoundEvidenceAndRelationshipWaves()
    {
        var catalog = CompiledSemanticWorkflowCatalog.FromJson(await File.ReadAllTextAsync(MappingPath));
        var plan = catalog.Get("supplier-risk-review");
        Assert.Equal(new SemanticWorkflowEvidenceReference("supplier-risk-review-request", "1.0.0"), plan.Input);
        var calls = new System.Collections.Concurrent.ConcurrentBag<SemanticWorkflowOperationCall>();
        var authorized = new System.Collections.Concurrent.ConcurrentBag<string>();
        var executor = new CompiledSemanticWorkflowExecutor(catalog,
            new Authorizer(authorized), new Operations(calls));

        var result = await executor.ExecuteAsync("supplier-risk-review", "host-security-ref", plan.Input!,
            new Dictionary<string, object?> { ["supplierName"] = "Northwind Components" });

        Assert.Equal(6, result.Steps.Count);
        Assert.Equal(6, calls.Count);
        Assert.Equal(6, authorized.Count);
        Assert.Equal("Northwind Components", calls.Single(x => x.Step.Id == "supplier").Filters["Name"]);
        Assert.Equal(new object?[] { 7 }, calls.Single(x => x.Step.Id == "purchase-orders").ParentKeys);
    }

    [Fact]
    public async Task MissingEvidenceAndWrongEvidenceVersionAreRejected()
    {
        var catalog = CompiledSemanticWorkflowCatalog.FromJson(await File.ReadAllTextAsync(MappingPath));
        var plan = catalog.Get("supplier-risk-review");
        var executor = new CompiledSemanticWorkflowExecutor(catalog, new Authorizer([]), new Operations([]));
        await Assert.ThrowsAsync<StitchingException>(() => executor.ExecuteAsync("supplier-risk-review", "host-security-ref", plan.Input!,
            new Dictionary<string, object?>()));
        await Assert.ThrowsAsync<StitchingException>(() => executor.ExecuteAsync("supplier-risk-review", "host-security-ref",
            new SemanticWorkflowEvidenceReference("wrong", "1.0.0"), new Dictionary<string, object?> { ["supplierName"] = "Northwind" }));
    }

    private sealed class Authorizer(System.Collections.Concurrent.ConcurrentBag<string> seen) : ISemanticWorkflowStepAuthorization
    {
        public Task AuthorizeAsync(string securityContextReference, string workflow, SemanticWorkflowStep step,
            CancellationToken cancellationToken = default)
        {
            Assert.Equal("host-security-ref", securityContextReference);
            seen.Add(step.Id);
            return Task.CompletedTask;
        }
    }

    private sealed class Operations(System.Collections.Concurrent.ConcurrentBag<SemanticWorkflowOperationCall> seen) : ISemanticWorkflowOperationExecutor
    {
        public Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> ExecuteAsync(SemanticWorkflowOperationCall call,
            CancellationToken cancellationToken = default)
        {
            seen.Add(call);
            IReadOnlyList<IReadOnlyDictionary<string, object?>> rows = call.Step.Id switch
            {
                "supplier" => [new Dictionary<string, object?> { ["Id"] = 7, ["Name"] = "Northwind Components", ["Country"] = "NZ" }],
                "purchase-orders" => [new Dictionary<string, object?> { ["Id"] = 42, ["ExpectedArrival"] = "2026-12-12", ["SupplierId"] = 7 }],
                _ => Array.Empty<IReadOnlyDictionary<string, object?>>()
            };
            return Task.FromResult(rows);
        }
    }
}
