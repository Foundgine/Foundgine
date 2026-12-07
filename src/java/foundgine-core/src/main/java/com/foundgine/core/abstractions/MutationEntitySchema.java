package com.foundgine.core.abstractions;

import java.util.Map;
import java.util.Set;

/** <p> {@code primaryKeyColumn} is likewise nullable. */
public record MutationEntitySchema(
        EntityId id,
        String name,
        Set<ColumnId> columns,
        Map<FieldId, ColumnId> fields,
        ColumnId primaryKeyColumn) {}
