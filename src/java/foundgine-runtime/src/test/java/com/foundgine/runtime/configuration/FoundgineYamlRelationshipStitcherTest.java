package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.metadata.IntegrationMetadata.RelationshipMetadata;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Mirrors the C# FoundgineYamlRelationshipStitcherTests. */
class FoundgineYamlRelationshipStitcherTest {
    private static final UUID ADA = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) row.put((String) keyValues[i], keyValues[i + 1]);
        return row;
    }

    @Test
    @SuppressWarnings("unchecked")
    void manyRelationshipAttachesMatchingChildrenAndNeverMatchesNullKeys() {
        var customers = List.of(row("Id", ADA), row("Id", BOB), row("Id", null));
        var orders = List.of(row("Id", 1, "CustomerId", ADA), row("Id", 2, "CustomerId", ADA), row("Id", 3, "CustomerId", null));
        var relationship = new RelationshipMetadata("Orders", "Order", true, "Id", "CustomerId");
        var stitched = FoundgineYamlRelationshipStitcher.stitch(customers, orders, relationship);
        assertEquals(2, ((List<Object>) stitched.get(0).get("Orders")).size());
        assertTrue(((List<Object>) stitched.get(1).get("Orders")).isEmpty());
        assertTrue(((List<Object>) stitched.get(2).get("Orders")).isEmpty());
        assertFalse(customers.get(0).containsKey("Orders"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void oneRelationshipAttachesSingleRowOrNullAndFailsClosedWhenAmbiguous() {
        var orders = List.of(row("Id", 1, "CustomerId", ADA), row("Id", 2, "CustomerId", BOB));
        var relationship = new RelationshipMetadata("Customer", "Customer", false, "CustomerId", "Id");
        var one = FoundgineYamlRelationshipStitcher.stitch(orders, List.of(row("Id", ADA, "Name", "Ada")), relationship);
        assertEquals("Ada", ((Map<String, Object>) one.get(0).get("Customer")).get("Name"));
        assertNull(one.get(1).get("Customer"));

        var duplicate = List.of(row("Id", ADA), row("Id", ADA));
        assertThrows(IllegalStateException.class, () -> FoundgineYamlRelationshipStitcher.stitch(orders, duplicate, relationship));
    }
}
