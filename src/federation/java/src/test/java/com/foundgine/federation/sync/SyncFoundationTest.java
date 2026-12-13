package com.foundgine.federation.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.workflow.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Tenancy, envelope, values and in-memory transport of the sync runtime (no database needed). Mirrors the Python tenancy tests. */
class SyncFoundationTest {
    private static SyncPlan plan() {
        // surefire runs in the module directory: src/federation/java
        return SyncPlan.load(Path.of("..", "..", "..", "codegen", "output", "Customer360", "sync", "sync-plan.v1.json"));
    }

    @Test
    void messageKeyHoldsTenantAndAggregate() {
        assertEquals("dev-tenant:1", Tenancy.messageKey("dev-tenant", "1"));
        assertNotEquals(Tenancy.messageKey("dev-tenant", "1"), Tenancy.messageKey("other-tenant", "1"));
    }

    @Test
    void tenantIdIsValidated() {
        for (var bad : new String[] {"", " x", "x ", "a\nb", "x".repeat(129)}) assertThrows(IllegalArgumentException.class, () -> Tenancy.check(bad));
        assertThrows(IllegalArgumentException.class, () -> Tenancy.check(null));
        assertEquals(128, Tenancy.check("x".repeat(128)).length());
    }

    @Test
    void envelopeRoundTripsAndRequiresTenant() {
        var plan = plan();
        var crm = plan.service("crm-api");
        var event = Envelope.build("Customer@v1", "upserted", crm, "i1", "C1", 3, new LinkedHashMap<>(Map.of("Id", "C1")), null, null, "dev-tenant");
        var parsed = Envelope.parse(Json.canonical(event).getBytes(StandardCharsets.UTF_8));
        assertEquals("dev-tenant", parsed.tenant());
        assertEquals(3, parsed.version());
        assertEquals("Customer@v1", parsed.model());
        var noTenant = new LinkedHashMap<>(event);
        noTenant.remove("tenant");
        assertThrows(InvalidEventException.class, () -> Envelope.parse(Json.canonical(noTenant).getBytes(StandardCharsets.UTF_8)));
        var oldVersion = new LinkedHashMap<>(event);
        oldVersion.put("schemaVersion", 1L);
        assertThrows(InvalidEventException.class, () -> Envelope.parse(Json.canonical(oldVersion).getBytes(StandardCharsets.UTF_8)));
        assertThrows(InvalidEventException.class, () -> Envelope.parse("not json".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void valuesHaveOneCanonicalForm() {
        assertEquals("10.50", Values.normalize(Map.of("type", "decimal", "column", "a"), new java.math.BigDecimal("10.50")));
        assertEquals(7L, Values.normalize(Map.of("type", "int32", "column", "n"), "7"));
        assertEquals("2026-01-02T03:04:05.0000000Z", Values.normalize(Map.of("type", "datetime", "column", "t"), "2026-01-02T03:04:05Z"));
    }

    @Test
    void memoryTransportKeepsPartitionsAndOffsetsLikePythonAndCSharp() {
        // zlib CRC-32 % 3: dev-tenant:1 -> 0, other-tenant:1 -> 2 (the Python and C# in-memory transports agree)
        var transport = new MemoryTransport(3);
        transport.publish("t", "dev-tenant:1", "a".getBytes(StandardCharsets.UTF_8));
        transport.publish("t", "other-tenant:1", "b".getBytes(StandardCharsets.UTF_8));
        assertEquals(0, transport.messages("t").stream().filter(m -> m.key().equals("dev-tenant:1")).findFirst().orElseThrow().partition());
        assertEquals(2, transport.messages("t").stream().filter(m -> m.key().equals("other-tenant:1")).findFirst().orElseThrow().partition());
        try (var consumer = transport.consumer("g", List.of("t"))) {
            var first = consumer.poll(java.time.Duration.ZERO);
            assertTrue(first != null);
            consumer.commit(first);
        }
        try (var resumed = transport.consumer("g", List.of("t"))) {
            var next = resumed.poll(java.time.Duration.ZERO);
            assertTrue(next != null && !next.key().equals("dev-tenant:1"), "a new consumer of the group resumes after the committed offset");
        }
    }
}
