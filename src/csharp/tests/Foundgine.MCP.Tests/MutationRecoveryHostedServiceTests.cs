using Foundgine.Core.Execution.Mutation;
using Foundgine.Providers.Recovery;
using Foundgine.Runtime.ControlPlane.AuditLog;
using Foundgine.Runtime.Recovery;
using Xunit;

namespace Foundgine.MCP.Tests;

public sealed class MutationRecoveryHostedServiceTests
{
    private sealed class NeverReconciler : IMutationReconciler
    {
        public ValueTask<MutationReconciliationVerdict> ReconcileAsync(MutationReconciliationQuery query, CancellationToken cancellationToken = default)
            => ValueTask.FromResult(MutationReconciliationVerdict.Unknown("n/a"));
    }

    [Fact]
    public async Task TheHostedServiceRunsTheWorkerUntilTheHostStops()
    {
        var recovery = new MutationRecovery(new InMemoryMutationExecutionLedger(), new NeverReconciler(), new InMemoryAuditLog());
        var worker = new MutationRecoveryWorker(recovery,
            new MutationRecoveryWorkerOptions { PollInterval = TimeSpan.FromMilliseconds(10), JitterFraction = 0 });
        using var host = new MutationRecoveryHostedService(worker);

        await host.StartAsync(CancellationToken.None);
        var deadline = DateTime.UtcNow.AddSeconds(5);
        while (worker.Status.Passes < 1 && DateTime.UtcNow < deadline) await Task.Delay(10);
        Assert.True(worker.Status.Passes >= 1);
        Assert.True(worker.Status.Running);

        await host.StopAsync(CancellationToken.None);
        Assert.False(worker.Status.Running);
    }
}
