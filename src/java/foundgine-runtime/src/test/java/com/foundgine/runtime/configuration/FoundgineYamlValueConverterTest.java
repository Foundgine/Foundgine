package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Mirrors the C# FoundgineYamlValueConverterTests vectors. */
class FoundgineYamlValueConverterTest {
    private static Object convert(Object value, String type) {
        return FoundgineYamlValueConverter.convert(value, type, false, "Customer.Field");
    }

    @Test
    void convertsValidSourceValuesToSemanticTypes() {
        assertEquals(42, convert("42", "int32"));
        assertEquals(3L, convert(3.0d, "int64"));
        assertEquals(0, new BigDecimal("12.50").compareTo((BigDecimal) convert("12.50", "decimal")));
        assertEquals(true, convert("TRUE", "boolean"));
        assertEquals(UUID.fromString("3f2504e0-4f89-11d3-9a0c-0305e82c3301"), convert("3F2504E0-4F89-11D3-9A0C-0305E82C3301", "uuid"));
        assertEquals(LocalDate.of(2026, 12, 9), convert("2026-12-09", "date"));
        assertEquals(OffsetDateTime.of(2026, 12, 8, 21, 0, 0, 0, ZoneOffset.UTC), convert("2026-12-09T10:00:00+13:00", "datetime"));
        assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) convert("AQID", "binary"));
        assertEquals("1.5", convert(new BigDecimal("1.5"), "string"));
        assertNull(FoundgineYamlValueConverter.convert(null, "string", true, "Customer.Email"));
    }

    @Test
    void rejectsLossyOrMalformedValuesWithoutEchoingThem() {
        Object[][] vectors = {
            {2147483648L, "int32"}, {3.5d, "int64"}, {"abc", "decimal"}, {"yes", "boolean"}, {"not-a-guid", "uuid"},
            {"09/12/2026", "date"}, {"2026-12-09T10:00:00", "datetime"}, {"NaN", "float64"}, {"%%%", "binary"}, {null, "string"}
        };
        for (Object[] vector : vectors) {
            var failure = assertThrows(FoundgineYamlConversionException.class,
                    () -> FoundgineYamlValueConverter.convert(vector[0], (String) vector[1], false, "Customer.Field"));
            assertEquals("Customer.Field", failure.path());
            if (vector[0] instanceof String text) assertFalse(failure.getMessage().contains(text));
        }
    }
}
