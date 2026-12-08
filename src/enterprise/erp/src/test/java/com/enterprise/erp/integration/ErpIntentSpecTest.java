package com.enterprise.erp.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ErpIntentSpecTest {
    private static String rejected(Map<String, Object> intent) {
        return assertThrows(ErpIntentSpec.IntentRejectedException.class, () -> ErpIntentSpec.parse(intent)).getMessage();
    }

    @Test void parsesTheFullGrammar() {
        var spec = ErpIntentSpec.parse(Map.of(
                "read", "SalesOrder",
                "select", List.of("ErpOrderId", "Status"),
                "where", Map.of("CrmQuoteId", 7, "Status", List.of("Open", "Cancelled")),
                "orderBy", List.of(Map.of("field", "UpdatedAt", "direction", "DESC")),
                "take", 25));
        assertEquals("SalesOrder", spec.entity());
        assertEquals(List.of("ErpOrderId", "Status"), spec.select());
        assertEquals(2, spec.where().size());
        assertEquals(new ErpIntentSpec.Order("UpdatedAt", true), spec.orderBy().get(0));
        assertEquals(25, spec.take());
    }

    @Test void defaultsTakeAndDirection() {
        var spec = ErpIntentSpec.parse(Map.of("read", "Customer", "select", List.of("Name"),
                "orderBy", List.of(Map.of("field", "Name"))));
        assertEquals(ErpIntentSpec.DEFAULT_TAKE, spec.take());
        assertEquals(false, spec.orderBy().get(0).descending());
    }

    @Test void rejectsUnknownKeysSoNothingRidesAlong() {
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "sql", "select 1"))
                .contains("Unsupported intent key"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "tenantId", "other"))
                .contains("Unsupported intent key"));
    }

    @Test void rejectsBadNamesIncludingInjectionShapes() {
        for (var bad : List.of("Customer; drop table x", "a.b", "1abc", "", "a b", "Cust'omer", "x".repeat(65)))
            assertTrue(rejected(Map.of("read", bad, "select", List.of("Name"))).contains("Invalid name"), bad);
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name) or (1=1"))).contains("Invalid name"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "where", Map.of("Name or 1", "x")))
                .contains("Invalid name"));
        assertTrue(rejected(Map.of("select", List.of("Name"))).contains("Invalid name"));
    }

    @Test void rejectsBadSelectWhereOrderByAndTake() {
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of())).contains("select must list"));
        var tooMany = new ArrayList<Object>();
        for (int i = 0; i <= ErpIntentSpec.MAX_SELECT; i++) tooMany.add("F" + i);
        assertTrue(rejected(Map.of("read", "Customer", "select", tooMany)).contains("select must list"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "where", Map.of("Name", Map.of("$ne", "x"))))
                .contains("strings, numbers or booleans"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "where", Map.of("Name", List.of())))
                .contains("1 to"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"),
                "orderBy", List.of(Map.of("field", "Name", "direction", "sideways")))).contains("asc or desc"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"),
                "orderBy", List.of(Map.of("field", "Name", "extra", 1)))).contains("{field, direction}"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "take", 0)).contains("take must"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "take", 201)).contains("take must"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "take", 1.5)).contains("take must"));
        assertTrue(rejected(Map.of("read", "Customer", "select", List.of("Name"), "take", "10")).contains("take must"));
    }

    @Test void rejectsNullIntent() {
        assertTrue(assertThrows(ErpIntentSpec.IntentRejectedException.class, () -> ErpIntentSpec.parse(null))
                .getMessage().contains("no intent"));
    }
}
