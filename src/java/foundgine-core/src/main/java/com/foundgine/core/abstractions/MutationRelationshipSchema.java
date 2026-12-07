package com.foundgine.core.abstractions;

public record MutationRelationshipSchema(
        RelationshipId id,
        EntityId source,
        EntityId target,
        String name,
        ColumnId sourceColumn,
        ColumnId targetColumn) {}
