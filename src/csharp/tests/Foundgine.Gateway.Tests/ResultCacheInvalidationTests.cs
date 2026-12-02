using System.Text.Json;
using Foundgine.Core.Execution;
using Foundgine.Providers.Cache;
using Foundgine.Providers.Outbox;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Gateway.Tests;

/// <summary>
/// Wire format (shared conformance fixture), outbox publisher/consumer, and ten replicas wired through the real
/// <see cref="FoundgineOutboxDispatcher"/>. Replicas are objects in one process; this does not exercise Kafka,
/// RabbitMQ, Redis, PostgreSQL or KEDA. Mirrors the Java <c>ResultCacheInvalidationTest</c>.
/// </summary>
public sealed class ResultCacheInvalidationTests
{
    private const string Ns = "orders-prod";
    private static readonly ExecutionResult Rows = new(Array.Empty<ExecutionRow>());
    private static readonly TimeSpan Ttl = TimeSpan.FromMinutes(5);

    private static JsonDocument Fixture()
    {
        var overrideDir = Environment.GetEnvironmentVariable("FOUNDGINE_CONFORMANCE_DIR");
        if (overrideDir is not null) return JsonDocument.Parse(File.ReadAllText(Path.Combine(overrideDir, "result-cache-invalidation.json")));
        for (var d = new DirectoryInfo(AppContext.BaseDirectory); d is not null; d = d.Parent)
        {
            var candidate = Path.Combine(d.FullName, "conformance", "result-cache-invalidation.json");
            if (File.Exists(candidate)) return JsonDocument.Parse(File.ReadAllText(candidate));
        }
        throw new FileNotFoundException("Conformance vectors not found; set FOUNDGINE_CONFORMANCE_DIR.");
    }

    [Fact]
    public void Wire_format_matches_the_shared_conformance_fixture()
    {
        using var doc = Fixture();
        var root = doc.RootElement;
        Assert.Equal(ResultCacheInvalidationMessages.Topic, root.GetProperty("topic").GetString());
        Assert.Equal(ResultCacheInvalidationMessages.MaxPayloadBytes, root.GetProperty("maxPayloadBytes").GetInt32());

        foreach (var c in root.GetProperty("canonical").EnumerateArray())
        {
            var invalidation = new ResultCacheInvalidation(
                Guid.Parse(c.GetProperty("eventId").GetString()!), c.GetProperty("namespace").GetString()!,
                c.GetProperty("origin").GetString()!, c.GetProperty("originApplied").GetBoolean(),
                DateTimeOffset.Parse(c.GetProperty("occurredAt").GetString()!, System.Globalization.CultureInfo.InvariantCulture));
            var name = c.GetProperty("name").GetString();
            Assert.True(c.GetProperty("json").GetString() == ResultCacheInvalidationMessages.ToJson(invalidation), name);
            Assert.True(invalidation == ResultCacheInvalidationMessages.Parse(c.GetProperty("json").GetString()!), name);
        }

        foreach (var a in root.GetProperty("accepted").EnumerateArray())
        {
            var parsed = ResultCacheInvalidationMessages.Parse(a.GetProperty("json").GetString()!);
            Assert.Contains("\"occurredAt\":\"" + a.GetProperty("expectOccurredAtUtc").GetString() + "\"",
                ResultCacheInvalidationMessages.ToJson(parsed));
        }

        foreach (var r in root.GetProperty("rejected").EnumerateArray())
            Assert.Throws<FormatException>(() => ResultCacheInvalidationMessages.Parse(r.GetProperty("json").GetString()!));
    }

    [Fact]
    public void Message_uses_the_event_id_as_the_outbox_idempotency_key()
    {
        var evt = new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow);
        var message = ResultCacheInvalidationMessages.ToMessage(evt);
        Assert.Equal(evt.EventId, message.Id);
        Assert.Equal(ResultCacheInvalidationMessages.Topic, message.Topic);
        Assert.Equal(Ns, message.Key);
        Assert.Equal(ResultCacheInvalidationMessages.DefaultTenantId, message.TenantId);
        Assert.Equal(evt.EventId, ResultCacheInvalidationMessages.Parse(message.PayloadJson).EventId);
    }

    [Fact]
    public void Consumer_ignores_foreign_topics_and_rejects_malformed_payloads()
    {
        var consumer = new ResultCacheInvalidationConsumer(
            new PropagatingResultCache(new MemoryResultCache(), new NullPublisher(), Ns));
        Assert.Null(consumer.Handle(new FoundgineOutboxMessage(Guid.NewGuid(), "t", "orders", "{}")));
        Assert.Throws<FormatException>(() => consumer.Handle(
            new FoundgineOutboxMessage(Guid.NewGuid(), "t", ResultCacheInvalidationMessages.Topic, "{\"v\":1")));
    }

    [Fact]
    public void Applying_the_same_message_twice_through_the_consumer_invalidates_once()
    {
        var inner = new CountingCache();
        var consumer = new ResultCacheInvalidationConsumer(new PropagatingResultCache(inner, new NullPublisher(), Ns, "pod-2"));
        var message = ResultCacheInvalidationMessages.ToMessage(new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow));

        Assert.Equal(ResultCacheInvalidationOutcome.Applied, consumer.Handle(message));
        Assert.Equal(ResultCacheInvalidationOutcome.Duplicate, consumer.Handle(message));
        Assert.Equal(1, inner.Invalidations);
    }

    [Fact]
    public void Outbox_publisher_enqueues_idempotently_by_event_id()
    {
        var outbox = new InMemoryOutbox();
        var publisher = new OutboxResultCacheInvalidationPublisher(outbox);
        var evt = new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow);
        publisher.Publish(evt);
        publisher.Publish(evt);
        Assert.Equal(1, outbox.PendingCount);
    }

    [Fact]
    public async Task Local_caches_on_ten_replicas_converge_through_the_outbox_with_retries_and_redelivery()
    {
        var outbox = new InMemoryOutbox();
        var time = new ManualTime();
        var inners = new List<CountingCache>();
        var caches = new List<PropagatingResultCache>();
        var consumers = new List<ResultCacheInvalidationConsumer>();
        for (var i = 0; i < 10; i++)
        {
            var inner = new CountingCache();
            var cache = new PropagatingResultCache(inner, new OutboxResultCacheInvalidationPublisher(outbox), Ns, "pod-" + i);
            inners.Add(inner);
            caches.Add(cache);
            consumers.Add(new ResultCacheInvalidationConsumer(cache));
        }
        foreach (var c in caches) Assert.True(c.TrySetResult("q", Rows, Ttl, c.Generation));

        var replica7Attempts = 0;
        var broker = new Broker(message =>
        {
            for (var i = 0; i < consumers.Count; i++)
            {
                if (i == 7 && replica7Attempts++ == 0) throw new InvalidOperationException("replica 7 unreachable");
                consumers[i].Handle(message);
            }
        });
        var dispatcher = new FoundgineOutboxDispatcher(outbox, broker,
            new FoundgineOutboxDispatcherOptions { BaseBackoff = TimeSpan.FromSeconds(2) }, timeProvider: time);

        caches[4].InvalidateAll(); // a write on pod-4 (its own inner cache already invalidated)
        Assert.Equal(1, outbox.PendingCount);

        Assert.Equal(1, await dispatcher.DispatchOnceAsync()); // first delivery fails at replica 7
        Assert.Equal(1, outbox.PendingCount);                  // retained for retry, not lost
        Assert.Equal(0, await dispatcher.DispatchOnceAsync()); // backoff not elapsed
        time.Advance(TimeSpan.FromSeconds(5));
        Assert.Equal(1, await dispatcher.DispatchOnceAsync()); // redelivered to everyone
        Assert.Equal(0, outbox.PendingCount);

        Assert.All(caches, c => Assert.False(c.TryGetResult("q", out _)));
        // pod-4 invalidated itself once; every other replica exactly once despite the redelivery.
        Assert.All(inners, i => Assert.Equal(1, i.Invalidations));
    }

    private sealed class NullPublisher : IResultCacheInvalidationPublisher
    {
        public void Publish(ResultCacheInvalidation invalidation) { }
    }

    private sealed class Broker(Action<FoundgineOutboxMessage> deliver) : IFoundgineOutboxPublisher
    {
        public ValueTask PublishAsync(FoundgineOutboxMessage message, CancellationToken cancellationToken = default)
        {
            deliver(message);
            return ValueTask.CompletedTask;
        }
    }

    private sealed class ManualTime : TimeProvider
    {
        private DateTimeOffset _now = new(2026, 12, 3, 0, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => _now;
        public void Advance(TimeSpan by) => _now += by;
    }

    private sealed class CountingCache : IResultCache
    {
        private readonly MemoryResultCache _cache = new();
        public int Invalidations { get; private set; }
        public long Generation => _cache.Generation;
        public bool TryGetResult(string key, out CachedResult result) => _cache.TryGetResult(key, out result);
        public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration) => _cache.TrySetResult(key, result, ttl, observedGeneration);
        public bool TryGetHandle(string token, out ResultHandle handle) => _cache.TryGetHandle(token, out handle);
        public void SetHandle(string token, ResultHandle handle, TimeSpan ttl) => _cache.SetHandle(token, handle, ttl);
        public void InvalidateAll() { Invalidations++; _cache.InvalidateAll(); }
    }

    /// <summary>Minimal outbox: idempotent enqueue, lease due messages, complete removes, fail schedules a retry.</summary>
    private sealed class InMemoryOutbox : IFoundgineGatewayOutbox, IFoundgineGatewayOutboxStore
    {
        private readonly object _gate = new();
        private readonly Dictionary<Guid, FoundgineOutboxMessage> _pending = new();
        private readonly Dictionary<Guid, DateTimeOffset> _due = new();
        private readonly Dictionary<Guid, int> _attempts = new();

        public int PendingCount { get { lock (_gate) return _pending.Count; } }

        public ValueTask EnqueueAsync(FoundgineOutboxMessage message, CancellationToken cancellationToken = default)
        {
            lock (_gate)
            {
                if (_pending.TryAdd(message.Id, message))
                {
                    _due[message.Id] = DateTimeOffset.MinValue;
                    _attempts[message.Id] = 0;
                }
            }
            return ValueTask.CompletedTask;
        }

        public ValueTask<IReadOnlyList<FoundgineOutboxLease>> LeaseAsync(
            int batchSize, TimeSpan leaseDuration, DateTimeOffset now, CancellationToken cancellationToken = default)
        {
            var leases = new List<FoundgineOutboxLease>();
            lock (_gate)
            {
                foreach (var message in _pending.Values.ToList())
                {
                    if (leases.Count >= batchSize || _due[message.Id] > now) continue;
                    _attempts[message.Id]++;
                    _due[message.Id] = now + leaseDuration;
                    leases.Add(new FoundgineOutboxLease(message, _attempts[message.Id], Guid.NewGuid()));
                }
            }
            return ValueTask.FromResult<IReadOnlyList<FoundgineOutboxLease>>(leases);
        }

        public ValueTask<bool> CompleteAsync(FoundgineOutboxLease lease, DateTimeOffset now, CancellationToken cancellationToken = default)
        {
            lock (_gate) return ValueTask.FromResult(_pending.Remove(lease.Message.Id));
        }

        public ValueTask<bool> FailAsync(FoundgineOutboxLease lease, string error, DateTimeOffset? retryAt, DateTimeOffset now,
            CancellationToken cancellationToken = default)
        {
            lock (_gate)
            {
                if (retryAt is null) return ValueTask.FromResult(_pending.Remove(lease.Message.Id));
                _due[lease.Message.Id] = retryAt.Value;
                return ValueTask.FromResult(true);
            }
        }
    }
}
