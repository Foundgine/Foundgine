using System;
using System.Collections.Generic;
using System.Security;
using System.Threading.Tasks;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Xunit;
using static Foundgine.Configuration.Tests.StitchingTestSupport;

namespace Foundgine.Configuration.Tests;

/// <summary>Segment-level tests of the stitched executor with fake per-segment engines.</summary>
public sealed class FoundgineYamlStitchedExecutorTests
{
    private static readonly Guid Ada = Guid.Parse("11111111-1111-1111-1111-111111111111");
    private static readonly Guid Bob = Guid.Parse("22222222-2222-2222-2222-222222222222");

    private static IntegrationMetadata Integration()
    {
        var customer = new IntegrationModelMetadata("Customer", "v1",
            new[] { new IntegrationPropertyMetadata("Id", "uuid", false), new IntegrationPropertyMetadata("Name", "string", false) },
            new[] { new IntegrationRelationshipMetadata("Orders", "Order", true, "Id", "CustomerId") },
            Array.Empty<string>(), false, Array.Empty<string>());
        var order = new IntegrationModelMetadata("Order", "v1",
            new[]
            {
                new IntegrationPropertyMetadata("Id", "int32", false), new IntegrationPropertyMetadata("CustomerId", "uuid", false),
                new IntegrationPropertyMetadata("Total", "decimal", false),
            },
            Array.Empty<IntegrationRelationshipMetadata>(), Array.Empty<string>(), false, Array.Empty<string>());
        return new IntegrationMetadata("D", "v1", "fp", Array.Empty<DatabaseSourceMetadata>(), Array.Empty<ApiSourceMetadata>(),
            Array.Empty<ApiDomainMetadata>(), Array.Empty<IntegrationOperationMetadata>())
        { Models = new[] { customer, order } };
    }

    private static readonly IReadOnlyDictionary<string, object?>[] Parents =
    {
        Row(("Id", Ada.ToString()), ("Name", "Ada")), Row(("Id", Bob.ToString()), ("Name", "Bob")),
    };

    private static readonly IReadOnlyDictionary<string, object?>[] Children =
    {
        Row(("Id", 1), ("CustomerId", Ada.ToString()), ("Total", "10.50")),
        Row(("Id", 2), ("CustomerId", Ada.ToString()), ("Total", 4)),
    };

    private static FoundgineYamlStitchedExecutor Executor(FakeSegmentExecutor parentEngine, FakeSegmentExecutor childEngine, int maxJoinKeys = FoundgineYamlStitchedExecutor.DefaultMaxJoinKeys)
    {
        var integration = Integration();
        return new FoundgineYamlStitchedExecutor(integration, new FoundgineYamlMappingProjector(integration, _ => null),
            parentEngine, childEngine, maxJoinKeys);
    }

    [Fact]
    public async Task StitchesChildrenUnderOwnWarrantAndPassesProjectedKeys()
    {
        var parentEngine = new FakeSegmentExecutor(Parents);
        var childEngine = new FakeSegmentExecutor(Children);
        IReadOnlySet<object>? keys = null;
        var result = await Executor(parentEngine, childEngine).ExecuteAsync("Customer", "v1", "Orders",
            Request("Customer", Security("w-root")), k => { keys = k; return Request("Order", Security("w-child")); });

        Assert.NotNull(keys);
        Assert.True(keys!.SetEquals(new object[] { Ada, Bob }));
        Assert.Equal(2, ((IReadOnlyList<IReadOnlyDictionary<string, object?>>)result[0]["Orders"]!).Count);
        Assert.Empty((IReadOnlyList<IReadOnlyDictionary<string, object?>>)result[1]["Orders"]!);
        Assert.Equal("w-root", parentEngine.Seen[0].Security!.Warrant.Id);
        Assert.Equal("w-child", childEngine.Seen[0].Security!.Warrant.Id);
    }

    [Fact]
    public async Task ChildSegmentMustCarryItsOwnDistinctWarrant()
    {
        var shared = Security("w-shared");
        var executor = Executor(new FakeSegmentExecutor(Parents), new FakeSegmentExecutor(Children));
        await Assert.ThrowsAsync<SecurityException>(() => executor.ExecuteAsync("Customer", "v1", "Orders",
            Request("Customer", shared), _ => Request("Order", shared)));
        await Assert.ThrowsAsync<SecurityException>(() => executor.ExecuteAsync("Customer", "v1", "Orders",
            Request("Customer", Security("w-same-id")), _ => Request("Order", Security("w-same-id"))));
        await Assert.ThrowsAsync<SecurityException>(() => executor.ExecuteAsync("Customer", "v1", "Orders",
            Request("Customer", Security("w1")), _ => Request("Order", null)));
    }

    [Fact]
    public async Task ChildSegmentIsNotExecutedWhenParentHasNoJoinKeys()
    {
        var childEngine = new FakeSegmentExecutor(Children);
        var result = await Executor(new FakeSegmentExecutor(Array.Empty<IReadOnlyDictionary<string, object?>>()), childEngine)
            .ExecuteAsync("Customer", "v1", "Orders", Request("Customer", Security("w1")),
                _ => throw new Xunit.Sdk.XunitException("factory must not run"));
        Assert.Empty(result);
        Assert.Empty(childEngine.Seen);
    }

    [Fact]
    public async Task ParentSegmentMustCarryItsOwnWarrantBeforeExecution()
    {
        var parentEngine = new FakeSegmentExecutor(Parents);
        await Assert.ThrowsAsync<SecurityException>(() => Executor(parentEngine, new FakeSegmentExecutor(Children))
            .ExecuteAsync("Customer", "v1", "Orders", Request("Customer", null), _ => Request("Order", Security("w-child"))));
        Assert.Empty(parentEngine.Seen);
    }

    [Fact]
    public async Task JoinKeyLimitFailsClosedBeforeChildExecution()
    {
        var childEngine = new FakeSegmentExecutor(Children);
        await Assert.ThrowsAsync<InvalidOperationException>(() => Executor(new FakeSegmentExecutor(Parents), childEngine, 1)
            .ExecuteAsync("Customer", "v1", "Orders", Request("Customer", Security("w-root")),
                _ => Request("Order", Security("w-child"))));
        Assert.Empty(childEngine.Seen);
    }

    [Fact]
    public void JoinKeyLimitMustBePositive()
    {
        var integration = Integration();
        var projector = new FoundgineYamlMappingProjector(integration, _ => null);
        Assert.Throws<ArgumentOutOfRangeException>(() => new FoundgineYamlStitchedExecutor(integration, projector,
            new FakeSegmentExecutor(Parents), new FakeSegmentExecutor(Children), 0));
    }

    [Fact]
    public async Task UnknownRelationshipFailsBeforeExecution()
    {
        var parentEngine = new FakeSegmentExecutor(Parents);
        await Assert.ThrowsAsync<ArgumentException>(() => Executor(parentEngine, new FakeSegmentExecutor(Children))
            .ExecuteAsync("Customer", "v1", "Nope", Request("Customer", Security("w1")), _ => Request("Order", null)));
        Assert.Empty(parentEngine.Seen);
    }
}
