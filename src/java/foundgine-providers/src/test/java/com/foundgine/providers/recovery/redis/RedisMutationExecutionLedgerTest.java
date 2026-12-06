package com.foundgine.providers.recovery.redis;

import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.abandoned;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.newKey;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.prefix;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.server;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.started;
import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionState;
import com.foundgine.runtime.recovery.MutationLedgerException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The Redis ledger and lease store against a real Redis-protocol server; skipped unless {@code FOUNDGINE_REDIS} is set. */
class RedisMutationExecutionLedgerTest {
    private static RedisMutationExecutionLedger ledger(String prefix) {
        return new RedisMutationExecutionLedger(server(), prefix);
    }

    private static MutationExecutionRecord to(MutationExecutionRecord r, MutationExecutionState s, boolean audit) {
        var next = r.transition(s, Instant.now(), r.receipt(), r.affectedRows(), "test");
        return audit ? next.withAuditAcknowledged(Instant.now()) : next;
    }

    @Test
    void exactlyOneOfManyConcurrentCreatorsWins() throws Exception {
        var server = server(); // resolved here so a missing server skips the test instead of failing a worker thread
        String p = prefix();
        String key = newKey();
        var winners = new AtomicInteger();
        var start = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < 16; i++) {
            var rec = abandoned(key); // same identity, different request ids
            var t = new Thread(() -> {
                try {
                    start.await();
                    if (new RedisMutationExecutionLedger(server, p).tryCreate(rec).created()) winners.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            t.start();
            threads.add(t);
        }
        start.countDown();
        for (var t : threads) t.join();
        assertEquals(1, winners.get());
        assertEquals(1, ledger(p).listUnresolved(100).size());
    }

    @Test
    void createReturnsTheExistingRecordAndCompareAndSetRejectsAStaleWriter() {
        String p = prefix();
        var a = ledger(p);
        var b = ledger(p);
        var seed = abandoned(newKey());
        var first = a.tryCreate(seed);
        assertTrue(first.created());
        assertEquals(1, first.record().version());
        var dup = b.tryCreate(abandoned(seed.idempotencyKey()));
        assertFalse(dup.created());
        assertEquals(seed.requestId(), dup.record().requestId());

        var moved = to(first.record(), MutationExecutionState.IN_DOUBT, false);
        assertEquals(2, b.tryUpdate(1, moved).orElseThrow().version());
        assertTrue(a.tryUpdate(1, moved).isEmpty(), "the second writer at version 1 must lose");
        assertEquals(2, a.find("t", "s", seed.idempotencyKey()).orElseThrow().version());
        assertEquals(MutationExecutionState.IN_DOUBT, a.findByRequestId(seed.requestId()).orElseThrow().state());
        assertTrue(a.find("t", "s", "no-such-key").isEmpty());
        assertTrue(a.findByRequestId("no-such-request").isEmpty());
        assertTrue(a.tryUpdate(1, to(abandoned("never-created"), MutationExecutionState.ABORTED, false)).isEmpty());
    }

    @Test
    void unresolvedMembershipFollowsStateAndAuditAndIsOldestFirst() {
        String p = prefix();
        var l = ledger(p);
        Instant now = Instant.now();
        var oldest = l.tryCreate(started(newKey(), now.minusSeconds(300))).record();
        var middle = l.tryCreate(started(newKey(), now.minusSeconds(200))).record();
        var newest = l.tryCreate(started(newKey(), now.minusSeconds(100))).record();
        assertEquals(List.of(oldest.requestId(), middle.requestId(), newest.requestId()),
                l.listUnresolved(10).stream().map(MutationExecutionRecord::requestId).toList());
        assertEquals(List.of(oldest.requestId(), middle.requestId()),
                l.listUnresolved(2).stream().map(MutationExecutionRecord::requestId).toList());
        assertTrue(l.listUnresolved(0).isEmpty());

        var aborted = l.tryUpdate(1, to(oldest, MutationExecutionState.ABORTED, false)).orElseThrow();
        assertEquals(MutationExecutionState.ABORTED, aborted.state());
        var committed = l.tryUpdate(1, to(middle, MutationExecutionState.COMMITTED, false)).orElseThrow();
        // COMMITTED with an unacknowledged audit event still needs attention.
        assertEquals(List.of(middle.requestId(), newest.requestId()),
                l.listUnresolved(10).stream().map(MutationExecutionRecord::requestId).toList());
        assertTrue(l.tryUpdate(committed.version(), committed.withAuditAcknowledged(Instant.now())).isPresent());
        assertEquals(List.of(newest.requestId()),
                l.listUnresolved(10).stream().map(MutationExecutionRecord::requestId).toList());
    }

    @Test
    void reopeningAnAbortedAttemptMovesTheRequestIndex() {
        String p = prefix();
        var l = ledger(p);
        var created = l.tryCreate(abandoned(newKey())).record();
        var aborted = l.tryUpdate(1, to(created, MutationExecutionState.ABORTED, false)).orElseThrow();
        String newRequest = "req-" + UUID.randomUUID().toString().replace("-", "");
        var reopened = aborted.reopen(newRequest, "corr-2", Instant.now(), Instant.now().plusSeconds(60), aborted.receipt());
        assertTrue(l.tryUpdate(aborted.version(), reopened).isPresent());
        assertTrue(l.findByRequestId(created.requestId()).isEmpty(), "the superseded request id no longer resolves");
        assertEquals(MutationExecutionState.STARTED, l.findByRequestId(newRequest).orElseThrow().state());
        assertEquals(1, l.listUnresolved(10).size());
    }

    @Test
    void sameIdempotencyKeyIsIndependentAcrossSemanticVersionsAndContracts() {
        String p = prefix();
        var l = ledger(p);
        String key = newKey();
        var base = abandoned(key);
        java.util.function.BiFunction<String, String, MutationExecutionRecord> scoped = (v, f) ->
                new MutationExecutionRecord(base.tenant(), base.subject(), key,
                        "req-" + UUID.randomUUID().toString().replace("-", ""), base.planFingerprint(), base.correlationId(),
                        base.state(), base.attempt(), 0, base.startedAt(), base.updatedAt(), base.leaseExpiresAt(),
                        base.receipt(), base.affectedRows(), base.auditAcknowledged(), base.resolution(), v, f);
        var v1a = scoped.apply("v1", "contract-a");
        var v1b = scoped.apply("v1", "contract-b");
        assertTrue(l.tryCreate(v1a).created());
        assertTrue(l.tryCreate(v1b).created());
        assertEquals(v1a.requestId(), l.find("t", "s", key, "v1", "contract-a").orElseThrow().requestId());
        assertEquals(v1b.requestId(), l.find("t", "s", key, "v1", "contract-b").orElseThrow().requestId());
        assertTrue(l.find("t", "s", key).isEmpty());
    }

    @Test
    void recoveryLeaseIsExclusiveAndFencesASupersededWorker() {
        String p = prefix();
        var a = ledger(p);
        var b = ledger(p);
        var created = a.tryCreate(abandoned(newKey())).record();
        String id = created.requestId();
        var first = a.tryAcquireRecoveryLease(id, "replica-a", Duration.ofMinutes(1)).orElseThrow();
        assertEquals(1, first.epoch());
        assertTrue(b.tryAcquireRecoveryLease(id, "replica-b", Duration.ofMinutes(1)).isEmpty());
        a.releaseRecoveryLease(first);
        var second = b.tryAcquireRecoveryLease(id, "replica-b", Duration.ofMinutes(1)).orElseThrow();
        assertEquals(2, second.epoch(), "release keeps the epoch, so the next owner gets a higher one");

        var next = to(created, MutationExecutionState.IN_DOUBT, false);
        assertTrue(a.tryUpdateWithRecoveryLease(1, next, first).isEmpty(), "the superseded owner is fenced");
        assertEquals(1, a.find("t", "s", created.idempotencyKey()).orElseThrow().version(), "nothing was written");
        assertTrue(b.tryUpdateWithRecoveryLease(1, next, second).isPresent());
        assertTrue(a.tryRenewRecoveryLease(first, Duration.ofMinutes(1)).isEmpty());
        b.releaseRecoveryLease(second);
    }

    @Test
    void anExpiredLeaseCannotRenewOrSettleButCanBeTakenOverWithAHigherEpoch() throws Exception {
        String p = prefix();
        var l = ledger(p);
        var created = l.tryCreate(abandoned(newKey())).record();
        var first = l.tryAcquireRecoveryLease(created.requestId(), "replica-a", Duration.ofMillis(200)).orElseThrow();
        var renewed = l.tryRenewRecoveryLease(first, Duration.ofMillis(200)).orElseThrow();
        assertTrue(renewed.expiresAt().isAfter(first.expiresAt().minusMillis(1)));
        Thread.sleep(450);
        assertTrue(l.tryRenewRecoveryLease(first, Duration.ofMinutes(1)).isEmpty(), "an expired lease cannot be renewed");
        assertTrue(l.tryUpdateWithRecoveryLease(1, to(created, MutationExecutionState.ABORTED, false), first).isEmpty(),
                "the fence refuses an expired lease");
        var takeover = l.tryAcquireRecoveryLease(created.requestId(), "replica-b", Duration.ofMinutes(1)).orElseThrow();
        assertEquals(2, takeover.epoch());
    }

    @Test
    void theFenceChecksTheEpochOnItsOwnWhenTheSameOwnerReacquires() throws Exception {
        String p = prefix();
        var l = ledger(p);
        var created = l.tryCreate(abandoned(newKey())).record();
        var old = l.tryAcquireRecoveryLease(created.requestId(), "replica-a", Duration.ofMillis(150)).orElseThrow();
        Thread.sleep(350);
        // The very same owner id acquires again: only the epoch tells the two leases apart.
        var current = l.tryAcquireRecoveryLease(created.requestId(), "replica-a", Duration.ofMinutes(1)).orElseThrow();
        assertEquals(2, current.epoch());
        var next = to(created, MutationExecutionState.IN_DOUBT, false);
        assertTrue(l.tryUpdateWithRecoveryLease(1, next, old).isEmpty(), "a stale epoch is fenced even for the same owner");
        assertTrue(l.tryRenewRecoveryLease(old, Duration.ofMinutes(1)).isEmpty());
        assertTrue(l.tryUpdateWithRecoveryLease(1, next, current).isPresent());
    }

    @Test
    void theFenceChecksTheOwnerOnItsOwnWhenTheEpochMatches() {
        var r = server();
        String p = prefix();
        var l = new RedisMutationExecutionLedger(r, p);
        var created = l.tryCreate(abandoned(newKey())).record();
        var mine = l.tryAcquireRecoveryLease(created.requestId(), "replica-a", Duration.ofMinutes(1)).orElseThrow();
        // Someone rewrites the owner without bumping the epoch: the fence must still refuse.
        r.command("HSET", p + "lease:" + created.requestId(), "owner", "intruder");
        var next = to(created, MutationExecutionState.IN_DOUBT, false);
        assertTrue(l.tryUpdateWithRecoveryLease(1, next, mine).isEmpty());
        assertTrue(l.tryRenewRecoveryLease(mine, Duration.ofMinutes(1)).isEmpty());
        l.releaseRecoveryLease(mine); // not the owner any more: must not expire the intruder's lease
        assertTrue(l.tryAcquireRecoveryLease(created.requestId(), "replica-b", Duration.ofMinutes(1)).isEmpty());
    }

    @Test
    void aLeaseOnASupersededAttemptCannotOverwriteTheReopenedRecord() {
        String p = prefix();
        var l = ledger(p);
        var created = l.tryCreate(abandoned(newKey())).record();
        var staleLease = l.tryAcquireRecoveryLease(created.requestId(), "replica-a", Duration.ofMinutes(1)).orElseThrow();
        // The attempt is aborted and reopened under a new request id while replica-a still holds its old lease.
        var aborted = l.tryUpdate(1, to(created, MutationExecutionState.ABORTED, false)).orElseThrow();
        String newRequest = "req-" + UUID.randomUUID().toString().replace("-", "");
        var reopened = l.tryUpdate(aborted.version(), aborted.reopen(newRequest, "corr-2", Instant.now(),
                Instant.now().plusSeconds(60), aborted.receipt())).orElseThrow();
        // Version and lease are both fine for this write; only the request id says it belongs to the old attempt.
        var stale = to(created, MutationExecutionState.COMMITTED, true);
        assertTrue(l.tryUpdateWithRecoveryLease(reopened.version(), stale, staleLease).isEmpty());
        assertEquals(newRequest, l.find("t", "s", created.idempotencyKey()).orElseThrow().requestId());
        assertEquals(MutationExecutionState.STARTED, l.find("t", "s", created.idempotencyKey()).orElseThrow().state());
    }

    @Test
    void aLeaseForADifferentRequestCannotSettleThisRecord() {
        String p = prefix();
        var l = ledger(p);
        var created = l.tryCreate(abandoned(newKey())).record();
        var other = l.tryCreate(abandoned(newKey())).record();
        var otherLease = l.tryAcquireRecoveryLease(other.requestId(), "replica-a", Duration.ofMinutes(1)).orElseThrow();
        assertThrows(IllegalArgumentException.class,
                () -> l.tryUpdateWithRecoveryLease(1, to(created, MutationExecutionState.ABORTED, false), otherLease));
    }

    @Test
    void validatesDurationAndPrefix() {
        var r = server();
        assertThrows(IllegalArgumentException.class, () -> new RedisMutationExecutionLedger(r, " "));
        assertThrows(IllegalArgumentException.class, () -> new RedisMutationExecutionLedger(r, "has space"));
        var l = new RedisMutationExecutionLedger(r, prefix());
        assertThrows(IllegalArgumentException.class, () -> l.tryAcquireRecoveryLease("r", "o", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> l.tryAcquireRecoveryLease("r", "o", Duration.ofHours(2)));
    }

    @Test
    void anUnreachableServerFailsClosedWithALedgerException() {
        var l = new RedisMutationExecutionLedger((script, keys, args) -> { throw new RuntimeException("connection refused"); });
        assertThrows(MutationLedgerException.class, () -> l.tryCreate(abandoned(newKey())));
        assertThrows(MutationLedgerException.class, () -> l.find("t", "s", "k"));
        assertThrows(MutationLedgerException.class, () -> l.listUnresolved(5));
        assertThrows(MutationLedgerException.class, () -> l.tryAcquireRecoveryLease("r", "o", Duration.ofSeconds(1)));
    }
}
