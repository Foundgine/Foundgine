package com.foundgine.providers.cache.invalidation;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.providers.json.FoundgineJson;
import com.foundgine.providers.outbox.FoundgineOutboxDispatcher;
import com.foundgine.providers.outbox.FoundgineOutboxDispatcherOptions;
import com.foundgine.providers.outbox.FoundgineOutboxLease;
import com.foundgine.providers.outbox.FoundgineOutboxMessage;
import com.foundgine.providers.outbox.IFoundgineGatewayOutbox;
import com.foundgine.providers.outbox.IFoundgineGatewayOutboxStore;
import com.foundgine.runtime.execution.IResultCache;
import com.foundgine.runtime.execution.MemoryResultCache;
import com.foundgine.runtime.execution.PropagatingResultCache;
import com.foundgine.runtime.execution.ResultCacheInvalidation;
import com.foundgine.runtime.execution.ResultCacheInvalidationOutcome;
import java.io.File;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Wire format (shared conformance fixture), outbox publisher/consumer, and ten replicas wired through the real
 * {@link FoundgineOutboxDispatcher}. Replicas are objects in one process; this does not exercise Kafka, RabbitMQ,
 * Redis, PostgreSQL or KEDA.
 */
class ResultCacheInvalidationTest {
    private static final String NS = "orders-prod";
    private static final ExecutionResult ROWS = new ExecutionResult(List.of());
    private static final Duration TTL = Duration.ofMinutes(5);

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fixture() throws Exception {
        String dir = System.getProperty("foundgine.conformance.dir");
        File f = new File(dir != null ? dir : "../../conformance", "result-cache-invalidation.json");
        if (!f.isFile()) throw new IllegalStateException("Conformance vectors not found: " + f.getAbsolutePath());
        return (Map<String, Object>) FoundgineJson.parse(Files.readString(f.toPath()));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> root, String name) {
        return (List<Map<String, Object>>) root.get(name);
    }

    @Test void wireFormatMatchesTheSharedConformanceFixture() throws Exception {
        var root = fixture();
        assertEquals(ResultCacheInvalidationMessages.TOPIC, root.get("topic"));
        assertEquals(ResultCacheInvalidationMessages.MAX_PAYLOAD_BYTES, ((Long) root.get("maxPayloadBytes")).intValue());
        for (var c : list(root, "canonical")) {
            var invalidation = new ResultCacheInvalidation(UUID.fromString((String) c.get("eventId")), (String) c.get("namespace"),
                    (String) c.get("origin"), (Boolean) c.get("originApplied"), Instant.parse((String) c.get("occurredAt")));
            assertEquals(c.get("json"), ResultCacheInvalidationMessages.toJson(invalidation), (String) c.get("name"));
            assertEquals(invalidation, ResultCacheInvalidationMessages.parse((String) c.get("json")), (String) c.get("name"));
        }
        for (var a : list(root, "accepted")) {
            var parsed = ResultCacheInvalidationMessages.parse((String) a.get("json"));
            var again = ResultCacheInvalidationMessages.toJson(parsed);
            assertTrue(again.contains("\"occurredAt\":\"" + a.get("expectOccurredAtUtc") + "\""), (String) a.get("name"));
        }
        for (var r : list(root, "rejected"))
            assertThrows(IllegalArgumentException.class, () -> ResultCacheInvalidationMessages.parse((String) r.get("json")));
    }

    @Test void messageUsesTheEventIdAsTheOutboxIdempotencyKey() {
        var event = new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now());
        var message = ResultCacheInvalidationMessages.toMessage(event);
        assertEquals(event.eventId(), message.id());
        assertEquals(ResultCacheInvalidationMessages.TOPIC, message.topic());
        assertEquals(NS, message.key());
        assertEquals(ResultCacheInvalidationMessages.DEFAULT_TENANT_ID, message.tenantId());
        assertEquals(event.eventId(), ResultCacheInvalidationMessages.parse(message.payloadJson()).eventId());
    }

    @Test void consumerIgnoresForeignTopicsAndRejectsMalformedPayloads() {
        var cache = new PropagatingResultCache(new MemoryResultCache(), e -> { }, NS);
        var consumer = new ResultCacheInvalidationConsumer(cache);
        assertNull(consumer.handle(new FoundgineOutboxMessage(UUID.randomUUID(), "t", "orders", "{}")));
        assertThrows(IllegalArgumentException.class, () -> consumer.handle(new FoundgineOutboxMessage(
                UUID.randomUUID(), "t", ResultCacheInvalidationMessages.TOPIC, "{\"v\":1")));
    }

    @Test void applyingTheSameMessageTwiceThroughTheConsumerInvalidatesOnce() {
        var inner = new CountingCache();
        var consumer = new ResultCacheInvalidationConsumer(new PropagatingResultCache(inner, e -> { }, NS, "pod-2",
                Duration.ofSeconds(1), 16, null, null));
        var message = ResultCacheInvalidationMessages.toMessage(new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now()));
        assertEquals(ResultCacheInvalidationOutcome.APPLIED, consumer.handle(message));
        assertEquals(ResultCacheInvalidationOutcome.DUPLICATE, consumer.handle(message));
        assertEquals(1, inner.invalidations);
    }

    @Test void outboxPublisherEnqueuesIdempotentlyByEventId() {
        var outbox = new InMemoryOutbox();
        var publisher = new OutboxResultCacheInvalidationPublisher(outbox);
        var event = new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now());
        publisher.publish(event);
        publisher.publish(event);
        assertEquals(1, outbox.pending.size());
    }

    @Test void localCachesOnTenReplicasConvergeThroughTheOutboxWithRetriesAndRedelivery() {
        var outbox = new InMemoryOutbox();
        var clock = new ManualClock();
        var inners = new ArrayList<CountingCache>();
        var caches = new ArrayList<PropagatingResultCache>();
        var consumers = new ArrayList<ResultCacheInvalidationConsumer>();
        for (int i = 0; i < 10; i++) {
            var inner = new CountingCache();
            var cache = new PropagatingResultCache(inner, new OutboxResultCacheInvalidationPublisher(outbox), NS, "pod-" + i,
                    Duration.ofSeconds(1), 64, null, null);
            inners.add(inner);
            caches.add(cache);
            consumers.add(new ResultCacheInvalidationConsumer(cache));
        }
        for (var c : caches) assertTrue(c.trySetResult("q", ROWS, TTL, c.generation()));

        var attemptsOnReplica7 = new int[1];
        var broker = (com.foundgine.providers.outbox.IFoundgineOutboxPublisher) message -> {
            for (int i = 0; i < consumers.size(); i++) {
                if (i == 7 && attemptsOnReplica7[0]++ == 0) throw new IllegalStateException("replica 7 unreachable");
                consumers.get(i).handle(message);
            }
        };
        var options = new FoundgineOutboxDispatcherOptions().baseBackoff(Duration.ofSeconds(2));
        var dispatcher = new FoundgineOutboxDispatcher(outbox, broker, options, null, clock);

        caches.get(4).invalidateAll(); // a write on pod-4 (its own inner cache already invalidated)
        assertEquals(1, outbox.pending.size());

        assertEquals(1, dispatcher.dispatchOnce());          // first delivery fails at replica 7
        assertEquals(1, outbox.pending.size());              // retained for retry, not lost
        assertEquals(0, dispatcher.dispatchOnce());          // backoff not elapsed
        clock.advance(Duration.ofSeconds(5));
        assertEquals(1, dispatcher.dispatchOnce());          // redelivered to everyone
        assertEquals(0, outbox.pending.size());

        for (var c : caches) assertNull(c.tryGetResult("q"));
        // pod-4 invalidated itself once; every other replica exactly once despite the redelivery.
        for (int i = 0; i < 10; i++) assertEquals(1, inners.get(i).invalidations, "replica " + i);
    }

    static final class ManualClock extends Clock {
        private Instant now = Instant.parse("2026-12-03T00:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static final class CountingCache implements IResultCache {
        final MemoryResultCache cache = new MemoryResultCache();
        int invalidations;
        @Override public long generation() { return cache.generation(); }
        @Override public CachedResult tryGetResult(String k) { return cache.tryGetResult(k); }
        @Override public boolean trySetResult(String k, ExecutionResult r, Duration t, long g) { return cache.trySetResult(k, r, t, g); }
        @Override public ResultHandle tryGetHandle(String t) { return cache.tryGetHandle(t); }
        @Override public void setHandle(String t, ResultHandle h, Duration ttl) { cache.setHandle(t, h, ttl); }
        @Override public void invalidateAll() { invalidations++; cache.invalidateAll(); }
    }

    /** Minimal outbox: idempotent enqueue, lease due messages, complete removes, fail schedules a retry. */
    static final class InMemoryOutbox implements IFoundgineGatewayOutbox, IFoundgineGatewayOutboxStore {
        final Map<UUID, FoundgineOutboxMessage> pending = new LinkedHashMap<>();
        final Map<UUID, Instant> due = new LinkedHashMap<>();
        final Map<UUID, Integer> attempts = new LinkedHashMap<>();
        @Override public synchronized void enqueue(FoundgineOutboxMessage m) {
            if (pending.putIfAbsent(m.id(), m) == null) { due.put(m.id(), Instant.MIN); attempts.put(m.id(), 0); }
        }
        @Override public synchronized List<FoundgineOutboxLease> lease(int batchSize, Duration leaseDuration, Instant now) {
            var out = new ArrayList<FoundgineOutboxLease>();
            for (var m : pending.values()) {
                if (out.size() >= batchSize || due.get(m.id()).isAfter(now)) continue;
                int attempt = attempts.merge(m.id(), 1, Integer::sum);
                due.put(m.id(), now.plus(leaseDuration));
                out.add(new FoundgineOutboxLease(m, attempt, UUID.randomUUID()));
            }
            return out;
        }
        @Override public synchronized boolean complete(FoundgineOutboxLease l, Instant now) {
            return pending.remove(l.message().id()) != null;
        }
        @Override public synchronized boolean fail(FoundgineOutboxLease l, String error, Instant retryAt, Instant now) {
            if (retryAt == null) return pending.remove(l.message().id()) != null;
            due.put(l.message().id(), retryAt);
            return true;
        }
    }
}
