package com.foundgine.providers.storage.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

final class SqlResultShapeParityTest {
    @Test
    void acceptsExactAuthorizedProjection() {
        assertDoesNotThrow(() ->
                SqlExecutionProvider.validateResultShape(List.of("id", "name"), List.of("id", "name")));
    }

    @Test
    void rejectsUnexpectedResultColumn() {
        IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> SqlExecutionProvider.validateResultShape(List.of("id"), List.of("id", "secret")));
        assertTrue(error.getMessage().contains("Unexpected"));
    }

    @Test
    void rejectsMissingResultColumn() {
        IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> SqlExecutionProvider.validateResultShape(
                        List.of("id", "name"), List.of("id")));
        assertTrue(error.getMessage().contains("Missing"));
    }

    @Test
    void rejectsDuplicateAuthorizedProjectionAlias() {
        assertThrows(
                IllegalStateException.class,
                () -> SqlExecutionProvider.validateResultShape(List.of("id", "id"), List.of("id", "id")));
    }

    @Test
    void rejectsDuplicateResultAlias() {
        assertThrows(
                IllegalStateException.class,
                () -> SqlExecutionProvider.validateResultShape(List.of("id"), List.of("id", "id")));
    }
}
