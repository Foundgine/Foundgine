package com.foundgine.providers.recovery.redis;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.providers.tools.mcp.redis.RespRedis;
import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionState;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Shared setup for the Redis ledger tests. Each test uses its own key prefix, so tests never see each other's records. */
final class RedisLedgerFixtures {
    private RedisLedgerFixtures() {}

    static RespRedis server() {
        RespRedis r = RespRedis.fromEnvironment();
        assumeTrue(r != null, "Set FOUNDGINE_REDIS=host:port to run the Redis mutation ledger tests.");
        return r;
    }

    /** A fresh prefix that keeps the default hash tag, so the keys stay valid on a Redis Cluster. */
    static String prefix() {
        return "{foundgine-test:" + UUID.randomUUID().toString().replace("-", "") + "}:";
    }

    static String newKey() {
        return "rl-" + UUID.randomUUID().toString().replace("-", "");
    }

    static MutationExecutionRecord started(String key, Instant startedAt) {
        String requestId = "req-" + UUID.randomUUID().toString().replace("-", "");
        var receipt = new ExecutionReceipt(requestId, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
                startedAt, startedAt, List.of(1), List.of("write"), "pending", null, null, null, null, null, null);
        return new MutationExecutionRecord("t", "s", key, requestId, "plan", "corr-" + key, MutationExecutionState.STARTED,
                1, 0, startedAt, startedAt, startedAt.plusSeconds(60), receipt, List.of(), false, null);
    }

    /** An execution whose lease ran out two minutes ago, so recovery treats it as abandoned. */
    static MutationExecutionRecord abandoned(String key) {
        Instant now = Instant.now();
        return started(key, now.minusSeconds(120));
    }

    static long serverMillis(RespRedis r) {
        var t = (List<?>) r.command("TIME");
        return Long.parseLong((String) t.get(0)) * 1000 + Long.parseLong((String) t.get(1)) / 1000;
    }
}
