package com.foundgine.providers.security.redis;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.providers.tools.mcp.redis.RespRedis;
import com.foundgine.runtime.semantics.FoundgineModelLifecycleState;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class RedisFoundgineVersionLifecycleCoordinatorTest {
    @Test void rejectsUnknownVersionBeforeRedisAccess() {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator((script, keys, args) -> { throw new AssertionError("Redis must not be called"); }, Set.of("v1"));
        assertThrows(IllegalArgumentException.class, () -> coordinator.getSnapshot("v2"));
    }

    @Test void failsClosedWhenRedisIsUnavailable() {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator((script, keys, args) -> { throw new IllegalStateException("offline"); }, Set.of("v1"));
        assertThrows(IllegalStateException.class, () -> coordinator.getSnapshot("v1"));
    }

    @Test void isolatesVersionKeysIntoDifferentClusterSlots() {
        var seen = new java.util.ArrayList<String>();
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator((script, keys, args) -> { seen.add(keys.get(0)); return List.of("ACTIVE", "1", "0"); }, Set.of("v1", "v2"));
        coordinator.getSnapshot("v1"); coordinator.getSnapshot("v2");
        assertNotEquals(seen.get(0), seen.get(1));
        assertTrue(seen.get(0).contains("{"));
    }

    @Test void redisCoordinatesAdmissionRenewalAndClusterRetirement() {
        RespRedis redis = RespRedis.fromEnvironment();
        Assumptions.assumeTrue(redis != null, "Set FOUNDGINE_REDIS to run live Redis integration tests.");
        String prefix = "foundgine:test:" + java.util.UUID.randomUUID().toString().replace("-", "");
        var a = new RedisFoundgineVersionLifecycleCoordinator(redis, Set.of("v1", "v2"), prefix);
        var b = new RedisFoundgineVersionLifecycleCoordinator(redis, Set.of("v1", "v2"), prefix);
        long leaseEpoch = a.acquireLease("v1", "replica-a-request-1", Duration.ofSeconds(30));
        assertEquals(1, b.getSnapshot("v1").activeLeaseCount());
        long retirementEpoch = b.beginRetirement("v1");
        assertTrue(retirementEpoch > leaseEpoch);
        assertThrows(IllegalStateException.class, () -> a.acquireLease("v1", "new-request", Duration.ofSeconds(30)));
        assertTrue(a.renewLease("v1", "replica-a-request-1", leaseEpoch, Duration.ofSeconds(30)));
        assertThrows(IllegalStateException.class, () -> b.completeRetirement("v1", retirementEpoch));
        a.releaseLease("v1", "replica-a-request-1", leaseEpoch);
        b.completeRetirement("v1", retirementEpoch);
        assertEquals(FoundgineModelLifecycleState.RETIRED, a.getSnapshot("v1").state());
        assertEquals(FoundgineModelLifecycleState.ACTIVE, a.getSnapshot("v2").state());
    }

    @Test void failsClosedWhenInitializedStateIsMissing() {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator((script, keys, args) -> List.of("ERR", "Lifecycle state is missing for an initialized version; failing closed."), Set.of("v1"));
        assertThrows(IllegalStateException.class, () -> coordinator.getSnapshot("v1"));
        assertThrows(IllegalStateException.class, () -> coordinator.beginRetirement("v1"));
        assertThrows(IllegalStateException.class, () -> coordinator.acquireLease("v1", "l", Duration.ofSeconds(1)));
    }

    @Test void acceptsLegacyMixedCaseStateReplies() {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator((script, keys, args) -> List.of("Retired", "3", "0"), Set.of("v1"));
        assertEquals(FoundgineModelLifecycleState.RETIRED, coordinator.getSnapshot("v1").state());
    }

    @Test void passesInitializedMarkerAsFourthKeyInSameSlot() {
        var seen = new java.util.ArrayList<List<String>>();
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator((script, keys, args) -> { seen.add(keys); return List.of("ACTIVE", "1", "0"); }, Set.of("v1"));
        coordinator.getSnapshot("v1");
        var keys = seen.get(0);
        assertEquals(4, keys.size());
        var tag = keys.get(0).substring(keys.get(0).indexOf('{'), keys.get(0).indexOf('}'));
        keys.forEach(k -> assertTrue(k.contains(tag + "}")));
    }

    @Test void redisFailsClosedWhenStateKeyIsLostAfterInitialization() {
        RespRedis redis = RespRedis.fromEnvironment();
        Assumptions.assumeTrue(redis != null, "Set FOUNDGINE_REDIS to run live Redis integration tests.");
        String prefix = "foundgine:test:" + java.util.UUID.randomUUID().toString().replace("-", "");
        var c = new RedisFoundgineVersionLifecycleCoordinator(redis, Set.of("v1"), prefix);
        assertEquals(FoundgineModelLifecycleState.ACTIVE, c.getSnapshot("v1").state());
        var keys = redis.eval("return redis.call('KEYS', ARGV[1])", List.of(), List.of(prefix + ":version-lifecycle:*:state"));
        assertEquals(1, keys.size());
        redis.eval("return {tostring(redis.call('DEL', KEYS[1]))}", List.of(keys.get(0)), List.of());
        assertThrows(IllegalStateException.class, () -> c.getSnapshot("v1"));
        assertThrows(IllegalStateException.class, () -> c.acquireLease("v1", "l", Duration.ofSeconds(5)));
    }
}
