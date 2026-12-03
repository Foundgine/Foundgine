package com.foundgine.runtime.execution;

/**
 * Sends an invalidation toward the other replicas. Provider independent: implement it over a transactional outbox,
 * Kafka, RabbitMQ, a Redis channel or anything else. Throwing is allowed; the cache records the failure and relies on
 * the TTL bound for replicas that miss the event.
 */
@FunctionalInterface
public interface IResultCacheInvalidationPublisher {
    void publish(ResultCacheInvalidation invalidation);
}
