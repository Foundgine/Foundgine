package com.foundgine.samples.supplychain.simple.yaml;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.metadata.MetadataRegistry;

import java.util.*;

/** Generic: lets the write engine read table and column facts from the generated metadata. */
final class MetadataMutationSchema implements MutationSchema {
    private final MetadataRegistry metadata;

    MetadataMutationSchema(MetadataRegistry metadata) { this.metadata = metadata; }

    @Override
    public MutationEntitySchema getEntity(EntityId id) {
        var entity = metadata.get(id);
        var fields = new LinkedHashMap<FieldId, ColumnId>();
        entity.effectiveFields().forEach(f -> fields.put(f.id(), f.column() == null ? null : f.column().columnId()));
        var columns = new LinkedHashSet<ColumnId>();
        entity.columns().forEach(c -> columns.add(c.id()));
        return new MutationEntitySchema(id, entity.name(), columns, fields,
                entity.primaryKey() == null ? null : entity.primaryKey().columnId());
    }

    @Override
    public MutationRelationshipSchema getRelationship(RelationshipId id) {
        var relationship = metadata.get(id);
        return new MutationRelationshipSchema(relationship.id(), relationship.source(), relationship.target(),
                relationship.name(), relationship.sourceKey().columnId(), relationship.targetKey().columnId());
    }
}
