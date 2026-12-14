using Foundgine.Federation.Sync;
using Temporalio.Client;
using Temporalio.Worker;

namespace Foundgine.Federation.Stitching;

/// <summary>
/// The process behind <c>POST /api/mutations</c>: the endpoint and the worker that runs its workflows. The worker token
/// carries one tenant, so one host writes for one tenant; the owners refuse any other.
/// </summary>
public static class MutationHost
{
    /// <summary>
    /// Who may call the endpoint: the JWT settings (<c>--jwt-issuer</c>, <c>--jwt-audience</c>, <c>--jwks-uri</c>, or the FEDERATION_JWT_*
    /// variables) when given, otherwise the static development tokens of dev-callers.yaml. The same rule as the owner write APIs.
    /// </summary>
    public static ICallerClaimsResolver CallerResolver(FederationDefinition definitions, Func<string, string?> option)
    {
        var issuer = option("--jwt-issuer") ?? Environment.GetEnvironmentVariable("FEDERATION_JWT_ISSUER");
        var audience = option("--jwt-audience") ?? Environment.GetEnvironmentVariable("FEDERATION_JWT_AUDIENCE");
        var jwks = option("--jwks-uri") ?? Environment.GetEnvironmentVariable("FEDERATION_JWKS_URI");
        if (issuer is null && audience is null && jwks is null)
        {
            Console.WriteLine("WARNING: no JWT settings; accepting only the static development tokens.");
            return DomainEndpoints.ForDevelopmentCallers(definitions);
        }
        if (issuer is null || audience is null || jwks is null)
            throw new ArgumentException("--jwt-issuer, --jwt-audience and --jwks-uri must be given together.");
        return new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = issuer, Audience = audience, JwksUri = jwks });
    }

    public static async Task<int> RunAsync(TemporalClient client, SyncPlan sync, IReadOnlyDictionary<string, Uri> owners, string workerToken,
                                           int port, ICallerClaimsResolver callers, CancellationToken stopping)
    {
        var plan = MutationPlan.Load(sync);
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
        var activities = new MutationActivities(new HttpStepPort(owners, workerToken, http));
        using var worker = new TemporalWorker(client, new TemporalWorkerOptions(MutationWorkflow.TaskQueue)
            .AddAllActivities(activities)
            .AddWorkflow<MutationWorkflow>());
        using var api = MutationApi.Start(port, plan, callers, new TemporalMutationRunner(client));
        Console.WriteLine($"serving mutations on port {port}");
        try
        {
            await worker.ExecuteAsync(stopping);
        }
        catch (OperationCanceledException) when (stopping.IsCancellationRequested)
        {
        }
        return 0;
    }
}
