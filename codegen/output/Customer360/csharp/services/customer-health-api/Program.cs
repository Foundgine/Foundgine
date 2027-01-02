using Foundgine.Federation;
using Foundgine.Federation.Stitching;
using Foundgine.Federation.Sync;
using Npgsql;
using Temporalio.Api.Enums.V1;
using Temporalio.Client;
using Temporalio.Worker;

// Usage: worker|reconcile|stop [--plan <sync-plan.v1.json>] [--temporal host:port] [--debezium]
//        mutations --port n [--plan <sync-plan.v1.json>] [--temporal host:port] [--definitions <dir>]
//                  [--jwt-issuer iss --jwt-audience aud --jwks-uri url]
// Environment: the composition service's FOUNDGINE_SECRET_<ASSET>_POSTGRES (Npgsql string; the name is in the sync plan), FOUNDGINE_SECRET_KAFKA_BOOTSTRAP,
//              FOUNDGINE_OPERATOR_TOKEN (a caller whose claims allow the write APIs of the owner services, see integration/dev-callers.yaml),
//              optional FOUNDGINE_<OWNER>_API URL overrides. `mutations` needs only FOUNDGINE_OPERATOR_TOKEN.
string? Option(string name) => Array.IndexOf(args, name) is var i && i >= 0 && i + 1 < args.Length ? args[i + 1] : null;
string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
    ? value : throw new InvalidOperationException($"set {name}");

var command = args.FirstOrDefault();
if (command is not ("worker" or "reconcile" or "stop" or "mutations"))
{
    Console.Error.WriteLine("usage: worker|reconcile|stop [--plan file] [--temporal host:port] [--debezium] | mutations --port n");
    return 2;
}

// Every owner write API this service talks to: (service id, URL override variable, default URL).
var ownerEndpoints = new[]
{
    ("commerce-api", "FOUNDGINE_COMMERCE_API", "http://localhost:4814"),
    ("crm-api", "FOUNDGINE_CRM_API", "http://localhost:4811"),
    ("finance-api", "FOUNDGINE_FINANCE_API", "http://localhost:4812"),
    ("support-api", "FOUNDGINE_SUPPORT_API", "http://localhost:4813"),
};
Uri OwnerUrl((string Id, string Env, string Default) o) => new(Environment.GetEnvironmentVariable(o.Env) ?? o.Default);

var client = await TemporalClient.ConnectAsync(new(Option("--temporal") ?? "localhost:7233"));

if (command == "mutations")
{
    if (Option("--port") is not { } portText || !int.TryParse(portText, out var port))
        throw new ArgumentException("--port is required");
    var syncPlan = SyncPlan.Load(Option("--plan") ?? GeneratedPaths.SyncPlan());
    var definitions = FederationDefinitions.Load(Option("--definitions") ?? GeneratedPaths.Definitions());
    var workerToken = Required("FOUNDGINE_OPERATOR_TOKEN");
    var endpoints = ownerEndpoints.ToDictionary(o => o.Item1, OwnerUrl);
    using var shutdown = new CancellationTokenSource();
    Console.CancelKeyPress += (_, e) => { e.Cancel = true; shutdown.Cancel(); };
    return await MutationHost.RunAsync(client, syncPlan, endpoints, workerToken, port,
        new TenantAdmissionResolver(MutationHost.CallerResolver(definitions, Option), definitions.AdmitsTenant), shutdown.Token);
}

if (command != "worker")
{
    var handle = client.GetWorkflowHandle<StitchingWorkflow>(StitchingWorkflow.WorkflowId);
    if (command == "reconcile") await handle.SignalAsync(w => w.ReconcileAsync());
    else await handle.SignalAsync(w => w.StopAsync());
    return 0;
}

var plan = SyncPlan.Load(Option("--plan") ?? GeneratedPaths.SyncPlan());
var database = FederationCommands.ConnectionString(plan, StitchingActivities.ServiceId);
var token = Required("FOUNDGINE_OPERATOR_TOKEN");
var owners = ownerEndpoints.Select(o => new SnapshotTarget(OwnerUrl(o), token)).ToList();

using var transport = new KafkaTransport(Required("FOUNDGINE_SECRET_KAFKA_BOOTSTRAP"));
using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
using var activities = new StitchingActivities(plan, transport, () =>
{
    var connection = new NpgsqlConnection(database);
    connection.Open();
    return connection;
}, owners, http, relayOutbox: !args.Contains("--debezium"));

using var stopping = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; stopping.Cancel(); };
using var worker = new TemporalWorker(client, new TemporalWorkerOptions(StitchingWorkflow.TaskQueue)
    .AddAllActivities(activities)
    .AddWorkflow<StitchingWorkflow>());

try
{
    await worker.ExecuteAsync(async () =>
    {
        // One instance per deployment: restarting a worker attaches to the running workflow.
        await client.StartWorkflowAsync(
            (StitchingWorkflow w) => w.RunAsync(new StitchingInput()),
            new(StitchingWorkflow.WorkflowId, StitchingWorkflow.TaskQueue)
            {
                IdConflictPolicy = WorkflowIdConflictPolicy.UseExisting,
            });
        await Task.Delay(Timeout.Infinite, stopping.Token);
    }, stopping.Token);
}
catch (OperationCanceledException) when (stopping.IsCancellationRequested)
{
}
return 0;
