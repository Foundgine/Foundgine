using Foundgine.Runtime;
using Foundgine.Runtime.Recovery;
using Foundgine.Runtime.Semantics;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.Extensions.Hosting;

namespace Foundgine.Providers.Recovery;

/// <summary>
/// Hosts a <see cref="MutationRecoveryWorker"/> for the application's lifetime. Every replica may run it: the
/// distributed recovery lease decides, per execution, which replica reconciles. Stopping the host cancels in-flight
/// reconciliations, which stop their provider calls and release their leases.
/// </summary>
public sealed class MutationRecoveryHostedService : BackgroundService
{
    private readonly MutationRecoveryWorker _worker;

    public MutationRecoveryHostedService(MutationRecoveryWorker worker)
        => _worker = worker ?? throw new ArgumentNullException(nameof(worker));

    /// <summary>The worker, for status and health reporting.</summary>
    public MutationRecoveryWorker Worker => _worker;

    protected override Task ExecuteAsync(CancellationToken stoppingToken) => _worker.RunAsync(stoppingToken);
}

public static class MutationRecoveryServiceCollectionExtensions
{
    /// <summary>
    /// Runs background recovery for the registered <see cref="IFoundgineMutations"/>: unresolved executions (abandoned,
    /// in doubt, or with an unacknowledged audit event) are reconciled on a schedule. Needs an execution ledger; when
    /// the engine has none the worker is not started. With version-scoped mutations each record is reconciled by the engine of
    /// the model version that wrote it (records of unknown, retired or changed versions stay unresolved and are counted as unroutable). Safe to run on every replica. Idempotent.
    /// </summary>
    public static IServiceCollection AddFoundgineMutationRecoveryWorker(
        this IServiceCollection services, MutationRecoveryWorkerOptions? options = null)
    {
        ArgumentNullException.ThrowIfNull(services);
        var validated = (options ?? MutationRecoveryWorkerOptions.Default).Validate();
        services.TryAddSingleton<MutationRecoveryWorker>(provider =>
        {
            // Version-scoped mutations register no host-level engine: recover through the versioned catalog instead, so
            // every active model version is reconciled by its own provider.
            if (provider.GetService<IFoundgineMutations>() is null
                && provider.GetService<IFoundgineVersionedMutationCatalog>() is { } versioned)
                return new MutationRecoveryWorker(
                    new FoundgineVersionedMutationRecoveryRouter(versioned, provider.GetRequiredService<IFoundgineModelCatalog>()),
                    validated, provider.GetService<TimeProvider>());
            var recovery = provider.GetRequiredService<IFoundgineMutations>().Recovery
                ?? throw new InvalidOperationException(
                    "Background recovery needs an execution ledger: set FoundgineOptions.MutationLedger or register an IMutationExecutionLedger.");
            return new MutationRecoveryWorker(recovery, validated, provider.GetService<TimeProvider>());
        });
        services.TryAddEnumerable(ServiceDescriptor.Singleton<IHostedService, MutationRecoveryHostedService>(
            provider => new MutationRecoveryHostedService(provider.GetRequiredService<MutationRecoveryWorker>())));
        return services;
    }
}
