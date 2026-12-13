using System.Data.Common;
using System.Net.Http.Headers;
using Foundgine.Federation.Sync;
using Temporalio.Activities;

namespace Foundgine.Federation.Stitching;

/// <summary>An owner write API to snapshot, with a credential holding its write claim for one tenant.</summary>
public sealed record SnapshotTarget(Uri Endpoint, string Token);

/// <summary>I/O of the stitching workflow. Touches only the composition service's own database; other services are reached by API and events.</summary>
public sealed class StitchingActivities(
    SyncPlan plan, ITransport transport, Func<DbConnection> connect, IReadOnlyList<SnapshotTarget> owners,
    HttpClient http, bool relayOutbox) : IDisposable
{
    public const string ServiceId = "customer-health-api";

    private readonly object gate = new();
    private readonly string instance = Federation.Sync.Federation.InstanceId(ServiceId);
    private DbConnection? connection;
    private ProjectionConsumer? projection;
    private ITransportConsumer? consumer;

    [Activity]
    public async Task RequestSnapshotsAsync()
    {
        foreach (var owner in owners)
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, new Uri(owner.Endpoint, "/api/snapshot"));
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", owner.Token);
            using var response = await http.SendAsync(request, ActivityExecutionContext.Current.CancellationToken);
            response.EnsureSuccessStatusCode();
        }
    }

    [Activity]
    public int StitchBatch() => Locked(p =>
    {
        consumer ??= transport.Consumer(p.Group, p.Topics);
        return p.Run(consumer, maxMessages: 500, idlePolls: 2, pollTimeout: TimeSpan.FromSeconds(1));
    });

    [Activity]
    public int CheckCompleteness() => Locked(p => p.CheckCompleteness().Count);

    /// <summary>Poller relay for local use. With Debezium capturing the outbox this is switched off (never run both).</summary>
    [Activity]
    public int PublishCompositeEvents() => Locked(_ =>
        relayOutbox ? new OutboxRelay(plan, ServiceId, connection!, transport).Drain() : 0);

    private int Locked(Func<ProjectionConsumer, int> action)
    {
        lock (gate)
        {
            try
            {
                if (projection is null)
                {
                    connection = connect();
                    projection = new ProjectionConsumer(plan, ServiceId, connection, transport, instance);
                }
                return action(projection);
            }
            catch
            {
                // Drop connection and consumer: the retry resumes from the last committed offset.
                Dispose();
                throw;
            }
        }
    }

    public void Dispose()
    {
        consumer?.Dispose();
        connection?.Dispose();
        (consumer, connection, projection) = (null, null, null);
    }
}
