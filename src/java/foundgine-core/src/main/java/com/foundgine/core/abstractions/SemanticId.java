package com.foundgine.core.abstractions;

/**
 * Common marker implemented by every stable 64-bit semantic identity type in this package (EntityId, FieldId,
 * ColumnId, ConnectionId, ModelId, RelationshipId, AuthorizationId).
 */
public interface SemanticId {
    /** The identity value, interpreted as an unsigned 64-bit integer. */
    long value();
}
