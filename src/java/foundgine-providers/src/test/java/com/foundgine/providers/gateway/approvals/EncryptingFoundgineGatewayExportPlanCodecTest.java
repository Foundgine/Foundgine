package com.foundgine.providers.gateway.approvals;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.runtime.PlanApproval;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Mirrors the C# EncryptingFoundgineGatewayExportPlanCodecTests. */
class EncryptingFoundgineGatewayExportPlanCodecTest {
    private final Keys keys = new Keys();
    private final Inner inner = new Inner();
    private final FoundgineGatewayExportPlanCodec codec = new EncryptingFoundgineGatewayExportPlanCodec(inner, keys);

    @Test
    void roundTripHidesTheSerializedPlan() {
        var plan = plan();
        var first = codec.encodePlan(plan);

        assertFalse(first.contains("secret-plan"));
        assertTrue(first.contains("\"kid\":\"k1\""));
        assertSame(plan, codec.decodePlan(first));
        assertNotEquals(first, codec.encodePlan(plan));
    }

    @Test
    void rotationKeepsOlderPayloadsReadableUntilTheirKeyIsRetired() {
        var plan = plan();
        var old = codec.encodePlan(plan);
        keys.current = "k2";

        assertTrue(codec.encodePlan(plan).contains("\"kid\":\"k2\""));
        assertSame(plan, codec.decodePlan(old));

        keys.store.remove("k1");
        assertThrows(RuntimeException.class, () -> codec.decodePlan(old));
    }

    @Test
    void anAlteredPayloadNeverReachesTheHostCodec() {
        var envelope = codec.encodePlan(plan());
        int at = envelope.indexOf("\"c\":\"") + 5;
        var tampered = envelope.substring(0, at) + (envelope.charAt(at) == 'A' ? 'B' : 'A')
                + envelope.substring(at + 1);

        for (var bad : List.of(tampered, envelope.replace("\"kid\":\"k1\"", "\"kid\":\"k2\""), "secret-plan-0"))
            assertThrows(IllegalStateException.class, () -> codec.decodePlan(bad));
        assertEquals(0, inner.decoded);
    }

    private static PlanApproval plan() {
        return new PlanApproval(new SemanticRequest(EntityId.create("Customer"), List.of(), null, null),
                "id", "fingerprint", "model", 1, 1, 1, 1, "alice", Instant.now());
    }

    private static final class Keys implements FoundgineGatewayApprovalKeyProvider {
        final Map<String, byte[]> store = new HashMap<>(Map.of("k1", new byte[32], "k2", filled()));
        String current = "k1";

        private static byte[] filled() {
            var key = new byte[32];
            java.util.Arrays.fill(key, (byte) 7);
            return key;
        }

        @Override public String currentKeyId() { return current; }

        @Override public byte[] key(String keyId) {
            var key = store.get(keyId);
            if (key == null) throw new IllegalStateException("unknown or retired key " + keyId);
            return key;
        }
    }

    private static final class Inner implements FoundgineGatewayExportPlanCodec {
        private final List<PlanApproval> plans = new ArrayList<>();
        int decoded;

        @Override public String encodePlan(PlanApproval plan) {
            plans.add(plan);
            return "secret-plan-" + (plans.size() - 1);
        }

        @Override public PlanApproval decodePlan(String payload) {
            decoded++;
            return plans.get(Integer.parseInt(payload.substring("secret-plan-".length())));
        }
    }
}
