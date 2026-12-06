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
}
