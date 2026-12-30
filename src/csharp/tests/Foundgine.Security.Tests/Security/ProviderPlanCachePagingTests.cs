using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Security;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Semantic.Security;
using Foundgine.Runtime;
using Foundgine.Runtime.Authorization;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>A compiled plan holds its page size and cursor, so each page needs its own cache entry.</summary>
public sealed class ProviderPlanCachePagingTests
{
    private static readonly EntityId Customer = new(1);

    [Theory]
    [InlineData(10, null, null, 10, null, null, 1)]
    [InlineData(10, null, null, 20, null, null, 2)]
    [InlineData(10, 0, null, 10, 10, null, 2)]
    [InlineData(10, null, "page-1", 10, null, "page-2", 2)]
    public async Task Another_page_of_the_same_query_executes(
        int limit, int? offset, string? after, int nextLimit, int? nextOffset, string? nextAfter, int compilations)
    {
        var compiler = new Compiler();
        var engine = new FoundgineEngine(
            new FoundgineOptions
            {
                Model = new SemanticModelBuilder()
                    .Entity(Customer, "Customer", c => c.Identity(new FieldId(1), "Id")).Build(),
                AuthorizationPolicy = new AllowAllSemanticAuthorizationPolicy()
            },
            compiler,
            new Provider());

        SemanticRequest Page(int take, int? skip, string? cursor) => new(Customer,
            [new SemanticSelection(new FieldId(1), null, [])],
            new SemanticQueryOptions(Limit: take, Offset: skip, After: cursor));

        await engine.ExecuteAsync(Page(limit, offset, after));
        await engine.ExecuteAsync(Page(nextLimit, nextOffset, nextAfter));
        await engine.ExecuteAsync(Page(limit, offset, after));

        // One compilation per distinct page; the repeated page is served from the cache.
        Assert.Equal(compilations, compiler.Count);
    }

    private sealed class Compiler : IProviderPlanCompiler, ISecurityInvariantProviderCompiler,
        IProviderSecurityConformanceEvaluator
    {
        public int Count;

        public IReadOnlyCollection<string> PreservedSecurityInvariants =>
            SecurityInvariantRegistry.AllInvariants.Select(x => x.Id).ToArray();

        public ProviderSecurityConformanceResult Evaluate(ExecutionIR ir, ProviderPlan plan) =>
            new(plan.Provider, ir.RequiredSecurityInvariants, ir.RequiredSecurityInvariants, Array.Empty<string>());

        public ProviderPlan Compile(ExecutionIR ir)
        {
            Count++;
            var plan = new Plan();
            ExecutionIRBoundary.BindProviderPlan(ir, plan);
            return plan;
        }
    }

    private sealed class Provider : IExecutionProvider
    {
        public Task<ExecutionResult> ExecuteAsync(
            ProviderPlan plan, ExecutionContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult(new ExecutionResult(Array.Empty<ExecutionRow>()));
    }

    private sealed record Plan() : ProviderPlan("test");
}
