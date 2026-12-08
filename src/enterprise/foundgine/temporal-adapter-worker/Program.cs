using Foundgine.Workflow.Temporal;
using Temporalio.Client;
using Temporalio.Worker;

// Hosts the C# CustomerFulfilmentWorkflow. Workflows only: the foundgine.intent.read activities run in the CRM and ERP
// services on their own task queues. The Java worker serves the same workflow type on the orchestration queue; a caller
// picks one by task queue (the CRM API's Temporal:FulfilmentTaskQueue), so run only one of them per queue.
var address = Env("TEMPORAL_ADDRESS", "localhost:7233");
var temporalNamespace = Env("TEMPORAL_NAMESPACE", "enterprise");
var taskQueue = Env("TEMPORAL_FULFILMENT_TASK_QUEUE", "fulfilment-dotnet");

using var stop = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; stop.Cancel(); };
using var sigterm = System.Runtime.InteropServices.PosixSignalRegistration.Create(
    System.Runtime.InteropServices.PosixSignal.SIGTERM, context => { context.Cancel = true; stop.Cancel(); });

var client = await TemporalClient.ConnectAsync(new TemporalClientConnectOptions(address) { Namespace = temporalNamespace });
using var worker = new TemporalWorker(client, new TemporalWorkerOptions(taskQueue).AddWorkflow<CustomerFulfilmentWorkflow>());

Console.WriteLine($"Fulfilment worker started: address={address} namespace={temporalNamespace} queue={taskQueue}");
try { await worker.ExecuteAsync(stop.Token); }
catch (OperationCanceledException) { /* shutdown */ }

static string Env(string key, string fallback) =>
    string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable(key)) ? fallback : Environment.GetEnvironmentVariable(key)!;
