namespace Foundgine.Runtime;

/// <summary>
/// "Every cached result for <see cref="Namespace"/> is now suspect." Carries no rows, keys or identity, so it is safe
/// to put on any broker. <see cref="EventId"/> is the idempotency key.
/// </summary>
/// <param name="EventId">Unique per invalidation. Consumers de-duplicate by it.</param>
/// <param name="Namespace">Matches <c>FoundgineOptions.ResultCacheNamespace</c>; replicas ignore other namespaces.</param>
/// <param name="OriginReplicaId">The replica that observed the write.</param>
/// <param name="OriginApplied">True when the origin already invalidated its own cache; false when that failed, so the origin must apply the event like any other replica.</param>
/// <param name="OccurredAt">Wall clock of the origin; informational only, never used for ordering.</param>
public sealed record ResultCacheInvalidation(
    Guid EventId,
    string Namespace,
    string OriginReplicaId,
    bool OriginApplied,
    DateTimeOffset OccurredAt);

/// <summary>
/// Sends an invalidation toward the other replicas. Provider independent: implement it over a transactional outbox,
/// Kafka, RabbitMQ, a Redis channel or anything else. Throwing is allowed; the cache records the failure and relies
/// on the TTL bound for replicas that miss the event.
/// </summary>
public interface IResultCacheInvalidationPublisher
{
    void Publish(ResultCacheInvalidation invalidation);
}

/// <summary>What <see cref="PropagatingResultCache.ApplyRemote"/> did with an invalidation event.</summary>
public enum ResultCacheInvalidationOutcome
{
    /// <summary>The inner cache was invalidated.</summary>
    Applied,
    /// <summary>The event belongs to a different cache namespace.</summary>
    IgnoredNamespace,
    /// <summary>This replica already invalidated for its own write.</summary>
    IgnoredOwnOrigin,
    /// <summary>The event id was already applied (broker redelivery or outbox retry).</summary>
    Duplicate
}
