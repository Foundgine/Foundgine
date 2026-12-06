using Foundgine.Core.Execution;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Planning.Tests.Execution;

public sealed class ExecutionContextVersionFenceTests
{
    [Fact]
    public void WithValues_PreservesExistingValuesAndCarriesVersionFence()
    {
        var deadline = DateTimeOffset.Parse("2026-12-07T00:00:00Z");
        var original = new ExecutionContext(new Dictionary<string, object?> { ["request"] = "r1" })
        { DeadlineUtc = deadline };
        var fenced = original.WithValues(new Dictionary<string, object?>
        {
            [ExecutionContext.VersionFenceVersionKey] = "v2",
            [ExecutionContext.VersionFenceEpochKey] = 17L,
            [ExecutionContext.VersionFenceLeaseIdKey] = "lease-1"
        });

        Assert.Equal(deadline, fenced.DeadlineUtc);
        Assert.Equal("r1", fenced.EffectiveValues["request"]);
        Assert.Equal("v2", fenced.VersionFenceVersion);
        Assert.Equal(17L, fenced.VersionFenceEpoch);
        Assert.Equal("lease-1", fenced.VersionFenceLeaseId);
        Assert.True(fenced.HasVersionFence);
        Assert.False(original.HasVersionFence);
    }

    [Fact]
    public void PartialFence_IsDetectable()
    {
        var partial = new ExecutionContext(new Dictionary<string, object?>
        {
            [ExecutionContext.VersionFenceVersionKey] = "v2"
        });
        Assert.True(partial.HasVersionFence);
        Assert.Null(partial.VersionFenceEpoch);
        Assert.Null(partial.VersionFenceLeaseId);
    }
}
