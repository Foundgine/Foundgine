package com.foundgine.core.semantic.configuration;

import com.foundgine.core.abstractions.AuthorizationId;
import com.foundgine.core.abstractions.ColumnId;
import com.foundgine.core.abstractions.ConnectionId;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.abstractions.ModelId;
import com.foundgine.core.abstractions.RelationshipId;
import com.foundgine.core.semantic.configuration.ConfigurationDefinitions.*;
import com.foundgine.core.semantic.metadata.AliasDeclaration;
import com.foundgine.core.semantic.metadata.AuthorizationMetadata;
import com.foundgine.core.semantic.metadata.ConnectionFieldMetadata;
import com.foundgine.core.semantic.metadata.ConnectionMetadata;
import com.foundgine.core.semantic.metadata.ConversionMetadata;
import com.foundgine.core.semantic.metadata.ColumnMetadata;
import com.foundgine.core.semantic.metadata.ColumnReference;
import com.foundgine.core.semantic.metadata.ForeignKeyMetadata;
import com.foundgine.core.semantic.metadata.CheckConstraintMetadata;
import com.foundgine.core.semantic.metadata.EntityMetadata;
import com.foundgine.core.semantic.metadata.FieldMetadata;
import com.foundgine.core.semantic.metadata.IndexMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.core.semantic.metadata.ModelMetadata;
import com.foundgine.core.semantic.metadata.RelationshipMetadata;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Joins the four kinds of configuration into the existing metadata records. Identities are
 * derived exactly as the annotation processor derives them (entity and field ids from semantic
 * names, column ids from storage name + column name), so metadata produced here is
 * interchangeable with generated metadata. Every problem found is reported together.
 */
final class FoundgineModelCompiler {
    private final FoundgineConfigurationContext context;
    private final List<String> errors = new ArrayList<>();
    private final Map<Class<?>, CompiledEntity> byModel = new LinkedHashMap<>();
    private final List<EntityMetadata> entities = new ArrayList<>();
    private final List<ModelMetadata> models = new ArrayList<>();
    private final List<RelationshipMetadata> relationships = new ArrayList<>();
    private final List<ConnectionMetadata> modelConnections = new ArrayList<>();
    private final List<AuthorizationMetadata> authorizations = new ArrayList<>();
    private final List<ConversionMetadata> conversions = new ArrayList<>();
    private com.foundgine.core.semantic.SemanticModel semanticOverlay;

    private FoundgineModelCompiler(FoundgineConfigurationContext context) {
        this.context = context;
    }

    static void compile(FoundgineConfigurationContext context, MetadataRegistry registry) {
        FoundgineModelCompiler compiler = new FoundgineModelCompiler(context);
        compiler.run();

        if (!compiler.errors.isEmpty()) {
            StringBuilder message = new StringBuilder("Foundgine model configuration is invalid:");
            for (String error : compiler.errors)
                message.append(System.lineSeparator()).append(" - ").append(error);
            throw new IllegalStateException(message.toString());
        }

        compiler.entities.forEach(registry::register);
        compiler.models.forEach(registry::register);
        compiler.relationships.forEach(registry::register);
        compiler.conversions.forEach(registry::register);
        compiler.modelConnections.forEach(registry::register);
        compiler.authorizations.forEach(registry::register);
        if (compiler.semanticOverlay != null) registry.registerSemanticOverlay(compiler.semanticOverlay);
    }

    private void run() {
        addImplicitConfiguration();

        Map<String, List<Class<?>>> bySimpleName = new LinkedHashMap<>();
        for (Class<?> type : context.models.keySet())
            bySimpleName.computeIfAbsent(type.getSimpleName(), k -> new ArrayList<>()).add(type);
        bySimpleName.forEach(
                (name, types) -> {
                    if (types.size() > 1)
                        errors.add(
                                "Models "
                                        + join(types.stream().map(Class::getName).toList())
                                        + " share the simple name '"
                                        + name
                                        + "'; semantic model names must be unique.");
                });

        List<EntityMapDefinition> maps = validMaps();
        List<ConnectionDefinition> connections = wellFormedConnections();
        Map<Class<?>, List<MemberRef>> connectionMembers = connectionMembers(connections);
        for (ModelConnectionDefinition modelConnection : context.modelConnections)
            for (ModelConnectionField field : modelConnection.fields)
                connectionMembers
                        .computeIfAbsent(modelConnection.entityType, k -> new ArrayList<>())
                        .add(field.target());

        for (EntityMapDefinition map : maps) compileEntity(map, connectionMembers);
        // Persistence-only row types are physical schema declarations even when they do not
        // participate in semantic entity mapping (for example transactional/outbox tables).
        Set<Class<?>> mappedStorageTypes = new HashSet<>();
        for (EntityMapDefinition map : maps) mappedStorageTypes.add(map.entityType);
        for (PersistenceDefinition persistence : context.persistence.values())
            if (!mappedStorageTypes.contains(persistence.entityType)) compileStorageOnlyEntity(persistence);

        for (ModelDefinition model : context.models.values()) {
            CompiledEntity compiled = byModel.get(model.modelType);
            this.models.add(
                    new ModelMetadata(
                            ModelId.create(model.modelType.getSimpleName()),
                            model.modelType.getSimpleName(),
                            compiled == null ? null : compiled.id,
                            model.minimumWeight));
        }

        List<ConnectionDefinition> checked = new ArrayList<>();
        for (ConnectionDefinition connection : connections)
            if (connectionMatchesMaps(connection)) checked.add(connection);
        compileRelationships(checked);
        compileModelConnections();
        compileSemanticOverlay();
    }

    /** Builds the inline semantic overlay once entity names and field naming are known; its errors are reported with the rest. */
    private void compileSemanticOverlay() {
        if (context.semanticOverlays.isEmpty()) return;
        var overlay = new com.foundgine.core.semantic.SemanticModelBuilder();
        int before = errors.size();
        for (var declare : context.semanticOverlays) {
            try {
                declare.accept(overlay, context);
            } catch (RuntimeException ex) {
                errors.add(ex.getMessage());
            }
        }
        if (errors.size() != before) return;
        try {
            semanticOverlay = overlay.build();
        } catch (RuntimeException ex) {
            errors.add("Semantic overlay: " + ex.getMessage());
        }
    }

    /**
     * An entity map is enough to define an entity: a model with no configuration gets its type name as the semantic
     * entity name, and a storage type with no persistence configuration gets its type name as the table. Both can
     * still be configured explicitly.
     */
    private void addImplicitConfiguration() {
        for (EntityMapDefinition map : new ArrayList<>(context.maps)) {
            if (!context.models.containsKey(map.modelType)) context.addModel(map.modelType);
            if (!context.persistence.containsKey(map.entityType)) context.addPersistence(map.entityType);
        }
    }

    // ---- model connections --------------------------------------------------------------

    private void compileModelConnections() {
        Map<List<Class<?>>, ConversionMetadata> declared = new LinkedHashMap<>();
        Map<List<Class<?>>, Object> declaredFunctions = new LinkedHashMap<>();
        Set<ConnectionId> seenConnections = new HashSet<>();
        Set<AuthorizationId> seenAuthorizations = new HashSet<>();

        for (ModelConnectionDefinition definition : context.modelConnections) {
            String label = definition.modelType.getSimpleName() + "." + definition.member;

            if (!context.models.containsKey(definition.modelType) || !byModel.containsKey(definition.modelType)) {
                errors.add(
                        "Connection "
                                + label
                                + ": "
                                + definition.modelType.getSimpleName()
                                + " needs a model configuration and an entity map.");
                continue;
            }

            CompiledEntity target = null;
            for (CompiledEntity candidate : byModel.values())
                if (candidate.entityType == definition.entityType) target = candidate;
            if (target == null) {
                errors.add(
                        "Connection "
                                + label
                                + ": "
                                + definition.entityType.getSimpleName()
                                + " is not the storage type of any entity map.");
                continue;
            }

            String modelName = definition.modelType.getSimpleName();
            String connectionName = definition.effectiveName();
            ConnectionId connectionId =
                    definition.explicitId != null
                            ? new ConnectionId(definition.explicitId)
                            : ConnectionId.create(modelName, connectionName);
            if (!seenConnections.add(connectionId)) {
                errors.add(
                        "Connection "
                                + label
                                + ": connection name '"
                                + connectionName
                                + "' (id "
                                + Long.toUnsignedString(connectionId.value())
                                + ") is used more than once.");
                continue;
            }

            List<ConnectionFieldMetadata> fields = new ArrayList<>();
            for (ModelConnectionField field : definition.fields) {
                Class<?> sourceType = field.source().type();
                Class<?> targetType = field.target().type();

                if (field.conversion() == null && sourceType != targetType) {
                    errors.add(
                            "Connection "
                                    + label
                                    + ": "
                                    + field.source().name()
                                    + " ("
                                    + sourceType.getSimpleName()
                                    + ") and "
                                    + field.target().name()
                                    + " ("
                                    + targetType.getSimpleName()
                                    + ") differ in type; use maps(source, target, convert).");
                    continue;
                }

                if (field.conversion() != null) {
                    ConversionMetadata conversion = field.conversion();
                    List<Class<?>> pair = List.of(conversion.sourceType(), conversion.targetType());
                    ConversionMetadata existing = declared.putIfAbsent(pair, conversion);
                    if (existing == null) declaredFunctions.put(pair, field.function());
                    // The same type pair may be reused only with the same function instance.
                    else if (declaredFunctions.get(pair) != field.function()) {
                        errors.add(
                                "Connection "
                                        + label
                                        + ": a different conversion "
                                        + conversion.sourceType().getSimpleName()
                                        + " -> "
                                        + conversion.targetType().getSimpleName()
                                        + " is already declared; one conversion exists per type pair.");
                        continue;
                    }
                }

                fields.add(
                        new ConnectionFieldMetadata(
                                field.source().name(),
                                field.target().name(),
                                sourceType,
                                targetType,
                                field.conversion() == null ? null : field.conversion().method()));
            }

            modelConnections.add(
                    new ConnectionMetadata(
                            connectionId,
                            ModelId.create(modelName),
                            target.id,
                            connectionName,
                            definition.member,
                            fields.isEmpty() ? null : fields));

            for (ModelConnectionAuthorization authorization : definition.authorizations) {
                AuthorizationId authorizationId =
                        authorization.explicitId() != null
                                ? new AuthorizationId(authorization.explicitId())
                                : AuthorizationId.create(modelName + "." + connectionName, authorization.name());
                if (!seenAuthorizations.add(authorizationId)) {
                    errors.add(
                            "Connection "
                                    + label
                                    + ": authorization '"
                                    + authorization.name()
                                    + "' is declared more than once.");
                    continue;
                }
                authorizations.add(
                        new AuthorizationMetadata(
                                authorizationId,
                                connectionId,
                                authorization.name(),
                                authorization.name(),
                                authorization.contextType(),
                                authorization.resourceType(),
                                authorization.expression(),
                                authorization.predicate()));
            }
        }

        conversions.addAll(declared.values());
    }


    // ---- maps -------------------------------------------------------------------------

    private List<EntityMapDefinition> validMaps() {
        List<EntityMapDefinition> valid = new ArrayList<>();
        for (EntityMapDefinition map : context.maps) {
            String label = map.modelType.getSimpleName() + " -> " + map.entityType.getSimpleName();
            if (!context.models.containsKey(map.modelType)) {
                errors.add(
                        "Entity map "
                                + label
                                + ": "
                                + map.modelType.getSimpleName()
                                + " has no FoundgineModelConfiguration.");
                continue;
            }
            if (!context.persistence.containsKey(map.entityType)) {
                errors.add(
                        "Entity map "
                                + label
                                + ": "
                                + map.entityType.getSimpleName()
                                + " has no FoundginePersistenceConfiguration.");
                continue;
            }
            valid.add(map);
        }

        Map<String, List<EntityMapDefinition>> byEntityName = new LinkedHashMap<>();
        for (EntityMapDefinition map : valid)
            byEntityName
                    .computeIfAbsent(entityNameOf(context.models.get(map.modelType)), k -> new ArrayList<>())
                    .add(map);
        byEntityName.forEach(
                (name, group) -> {
                    if (group.size() > 1)
                        errors.add(
                                "Models "
                                        + join(group.stream().map(m -> m.modelType.getSimpleName()).toList())
                                        + " share the semantic entity name '"
                                        + name
                                        + "'.");
                });
        return valid;
    }

    private static String entityNameOf(ModelDefinition model) {
        return model.entityName != null ? model.entityName : model.modelType.getSimpleName();
    }

    private static String storageNameOf(PersistenceDefinition persistence) {
        String table = persistence.table != null ? persistence.table : persistence.entityType.getSimpleName();
        return persistence.schema == null ? table : persistence.schema + "." + table;
    }

    // ---- connections ------------------------------------------------------------------

    private List<ConnectionDefinition> wellFormedConnections() {
        List<ConnectionDefinition> result = new ArrayList<>();
        for (ConnectionDefinition connection : context.connections) {
            String name = connectionName(connection);
            if (connection.sourceEntity == null || connection.targetEntity == null) {
                errors.add("Connection " + name + ": call using(SourceEntity.class, TargetEntity.class).");
                continue;
            }
            if (connection.foreignKey == null || connection.references == null) {
                errors.add("Connection " + name + ": call hasForeignKey(...).references(...).");
                continue;
            }
            result.add(connection);
        }
        return result;
    }

    private static String connectionName(ConnectionDefinition connection) {
        return connection.sourceModel.getSimpleName()
                + " -> "
                + connection.targetModel.getSimpleName()
                + (connection.navigation == null ? "" : " (" + connection.navigation + ")");
    }

    /** Storage members that connections use as keys; they become columns even when nothing else mentions them. */
    private static Map<Class<?>, List<MemberRef>> connectionMembers(List<ConnectionDefinition> connections) {
        Map<Class<?>, List<MemberRef>> result = new LinkedHashMap<>();
        for (ConnectionDefinition connection : connections) {
            Class<?> foreignKeyOwner =
                    connection.foreignKeyOnTarget ? connection.targetEntity : connection.sourceEntity;
            Class<?> principalOwner =
                    connection.foreignKeyOnTarget ? connection.sourceEntity : connection.targetEntity;
            result.computeIfAbsent(foreignKeyOwner, k -> new ArrayList<>()).add(connection.foreignKey);
            result.computeIfAbsent(principalOwner, k -> new ArrayList<>()).add(connection.references);
        }
        return result;
    }

    private boolean connectionMatchesMaps(ConnectionDefinition connection) {
        String name = connectionName(connection);
        CompiledEntity source = byModel.get(connection.sourceModel);
        CompiledEntity target = byModel.get(connection.targetModel);
        if (source == null || target == null) {
            errors.add("Connection " + name + ": both models need a model configuration and an entity map.");
            return false;
        }

        if (source.entityType != connection.sourceEntity || target.entityType != connection.targetEntity) {
            errors.add(
                    "Connection "
                            + name
                            + ": using("
                            + connection.sourceEntity.getSimpleName()
                            + ", "
                            + connection.targetEntity.getSimpleName()
                            + ") does not match the entity maps ("
                            + source.entityType.getSimpleName()
                            + ", "
                            + target.entityType.getSimpleName()
                            + ").");
            return false;
        }

        MemberRef foreignKey = connection.foreignKey;
        MemberRef principal = connection.references;
        if (PropertyReflection.box(foreignKey.type()) != PropertyReflection.box(principal.type())) {
            errors.add(
                    "Connection "
                            + name
                            + ": foreign key "
                            + foreignKey.name()
                            + " ("
                            + foreignKey.type().getSimpleName()
                            + ") and referenced key "
                            + principal.name()
                            + " ("
                            + principal.type().getSimpleName()
                            + ") must have the same type.");
            return false;
        }
        return true;
    }

    // ---- entities ---------------------------------------------------------------------

    private void compileEntity(EntityMapDefinition map, Map<Class<?>, List<MemberRef>> connectionMembers) {
        ModelDefinition model = context.models.get(map.modelType);
        PersistenceDefinition persistence = context.persistence.get(map.entityType);
        String entityName = entityNameOf(model);
        EntityId entityId = EntityId.create(entityName);
        String storageName = storageNameOf(persistence);
        String label = map.modelType.getSimpleName() + " -> " + map.entityType.getSimpleName();
        String entityLabel = map.entityType.getSimpleName();

        // Columns come from the persistence configuration plus anything the map or a connection
        // refers to. The persistence definition itself is never mutated.
        List<ColumnDefinition> columns = new ArrayList<>(persistence.columns);

        // Key convention: with no hasKey, a mapped storage member named id is the primary key. Its column goes first,
        // where hasKey(Entity::getId) called right after toTable would have put it.
        MemberRef conventionKey = null;
        if (persistence.key == null) {
            for (MemberPair pair : map.properties)
                if (pair.entity().name().equals("id")) {
                    conventionKey = pair.entity();
                    break;
                }
            if (conventionKey != null) {
                boolean present = false;
                for (ColumnDefinition existing : columns)
                    if (existing.member.name().equals("id")) present = true;
                if (!present) columns.add(0, new ColumnDefinition(conventionKey));
            }
        }

        for (MemberPair pair : map.properties) ensureColumn(columns, pair.entity());
        for (MemberRef member : connectionMembers.getOrDefault(map.entityType, List.of()))
            ensureColumn(columns, member);

        Map<String, List<String>> byColumnName = new LinkedHashMap<>();
        for (ColumnDefinition column : columns)
            byColumnName
                    .computeIfAbsent(column.effectiveColumnName(), k -> new ArrayList<>())
                    .add(column.member.name());
        byColumnName.forEach(
                (columnName, members) -> {
                    if (members.size() > 1)
                        errors.add(
                                entityLabel
                                        + ": members "
                                        + join(members)
                                        + " share the column name '"
                                        + columnName
                                        + "'.");
                });

        CompositeKeyLowering composite =
                lowerCompositeKey(entityLabel, persistence, persistence.key != null ? persistence.key : conventionKey, columns);

        CompiledEntity compiled = new CompiledEntity(map.entityType, entityName, entityId);
        List<ColumnMetadata> columnMetadata = new ArrayList<>();
        for (ColumnDefinition column : columns) {
            ColumnId columnId = ColumnId.create(storageName, column.effectiveColumnName());
            compiled.columns.put(column.member.name(), columnId);
            compiled.columnTypes.put(column.member.name(), column.member.type());
            boolean surrogate = composite != null && composite.isSurrogate(column);
            columnMetadata.add(
                    new ColumnMetadata(
                            columnId,
                            column.effectiveColumnName(),
                            null,
                            column.maxLength,
                            column.required || surrogate,
                            column.member.type(),
                            column.sqlType,
                            column.precision,
                            column.scale,
                            column.defaultExpression,
                            surrogate ? composite.identityGeneration() : column.identityGeneration));
        }

        Set<String> indexedMembers = new HashSet<>();
        for (List<MemberRef> index : persistence.indexes) indexedMembers.add(index.get(0).name());
        if (persistence.compositeKey != null) indexedMembers.add(persistence.compositeKey.get(0).name());

        Map<String, String> physicalByMember = new LinkedHashMap<>();
        for (ColumnDefinition column : columns)
            physicalByMember.put(column.member.name(), column.effectiveColumnName());
        List<IndexMetadata> indexMetadata = new ArrayList<>();
        String tableName = storageName.substring(storageName.lastIndexOf('.') + 1);
        for (int i = 0; i < persistence.indexes.size(); i++) {
            List<String> indexColumns = new ArrayList<>();
            for (MemberRef member : persistence.indexes.get(i)) indexColumns.add(physicalByMember.get(member.name()));
            IndexOptions options = persistence.indexOptions.get(i);
            String indexName =
                    options.name() != null
                            ? options.name()
                            : (options.unique() ? "ux_" : "ix_") + tableName + "_" + String.join("_", indexColumns);
            indexMetadata.add(new IndexMetadata(indexName, indexColumns, options.unique(), options.method(), options.operatorClass()));
        }
        addCompositeKeyIndex(persistence, physicalByMember, tableName, indexMetadata);

        List<FieldMetadata> fields = new ArrayList<>();
        Map<String, FieldMetadata> fieldByMember = new LinkedHashMap<>();
        for (MemberPair pair : map.properties) {
            String dimension = model.dimensions.get(pair.model().name());
            List<AliasDeclaration> aliases = model.fieldAliases.get(pair.model().name());
            String semanticName = model.fieldNaming.apply(pair.model().name());
            FieldMetadata fieldMetadata =
                    new FieldMetadata(
                            FieldId.create(entityName, semanticName),
                            semanticName,
                            pair.model().type(),
                            new ColumnReference(entityId, compiled.columns.get(pair.entity().name())),
                            dimension,
                            indexedMembers.contains(pair.entity().name()),
                            aliases == null || aliases.isEmpty() ? null : List.copyOf(aliases));
            fields.add(fieldMetadata);
            fieldByMember.put(pair.model().name(), fieldMetadata);
        }

        Set<String> mappedMembers = new HashSet<>();
        for (MemberPair pair : map.properties) mappedMembers.add(pair.model().name());
        for (String member : model.dimensions.keySet())
            if (!mappedMembers.contains(member))
                errors.add(label + ": dimension '" + member + "' refers to a member that is not mapped.");
        for (String member : model.fieldAliases.keySet())
            if (!mappedMembers.contains(member))
                errors.add(label + ": aliases on '" + member + "' refer to a member that is not mapped.");

        ColumnReference primaryKey = null;
        MemberRef keyMember = persistence.key != null ? persistence.key : conventionKey;
        if (keyMember == null) {
            if (persistence.compositeKey == null) // the composite-key lowering already reported the missing surrogate
                errors.add(entityLabel + ": no key declared; call hasKey(Entity::getId) or map a member named id.");
        } else {
            ColumnId keyColumn = compiled.columns.get(keyMember.name());
            primaryKey = new ColumnReference(entityId, keyColumn);
            boolean mapped =
                    fields.stream().anyMatch(f -> f.column() != null && f.column().columnId().equals(keyColumn));
            if (!mapped)
                errors.add(
                        label
                                + ": key member '"
                                + keyMember.name()
                                + "' is not mapped; map the model member that holds it.");
        }

        ColumnReference temporalColumn = null;
        if (model.event && model.occurredAtMember != null) {
            FieldMetadata field = fieldByMember.get(model.occurredAtMember);
            if (field == null)
                errors.add(label + ": event timestamp '" + model.occurredAtMember + "' is not mapped.");
            else temporalColumn = field.column();
        }

        byModel.put(map.modelType, compiled);
        entities.add(
                new EntityMetadata(
                        entityId,
                        entityName,
                        columnMetadata,
                        storageName,
                        fields,
                        primaryKey,
                        map.modelType,
                        model.event,
                        temporalColumn,
                        model.aliases.isEmpty() ? null : List.copyOf(model.aliases),
                        indexMetadata,
                        persistence.foreignKeys.stream().map(fk -> new ForeignKeyMetadata(
                                fk.name(), fk.columns().stream().map(m -> physicalByMember.get(m.name())).toList(),
                                fk.referencedTable(), fk.referencedColumns(), fk.onDelete(), fk.onUpdate())).toList(),
                        persistence.checks.stream().map(c -> new CheckConstraintMetadata(c.name(), c.expression())).toList(),
                        List.copyOf(persistence.extensions)));
    }

    private void compileStorageOnlyEntity(PersistenceDefinition persistence) {
        String entityName = persistence.entityType.getSimpleName();
        String storageName = storageNameOf(persistence);
        EntityId entityId = EntityId.create(entityName);
        List<ColumnDefinition> columns = new ArrayList<>(persistence.columns);
        Map<String, List<String>> byName = new LinkedHashMap<>();
        for (ColumnDefinition column : columns)
            byName.computeIfAbsent(column.effectiveColumnName(), ignored -> new ArrayList<>()).add(column.member.name());
        byName.forEach((name, members) -> {
            if (members.size() > 1) errors.add(entityName + ": members " + join(members) + " share the column name '" + name + "'.");
        });

        MemberRef keyMember = persistence.key;
        if (keyMember == null && persistence.compositeKey != null)
            for (ColumnDefinition column : columns)
                if (column.member.name().equals("id")) keyMember = column.member;
        CompositeKeyLowering composite = lowerCompositeKey(entityName, persistence, keyMember, columns);

        Map<String, String> physicalByMember = new LinkedHashMap<>();
        List<ColumnMetadata> metadata = new ArrayList<>();
        for (ColumnDefinition column : columns) {
            String name = column.effectiveColumnName();
            physicalByMember.put(column.member.name(), name);
            boolean surrogate = composite != null && composite.isSurrogate(column);
            metadata.add(new ColumnMetadata(ColumnId.create(storageName, name), name, null,
                    column.maxLength, column.required || surrogate, column.member.type(), column.sqlType,
                    column.precision, column.scale, column.defaultExpression,
                    surrogate ? composite.identityGeneration() : column.identityGeneration));
        }
        String keyColumn = null;
        if (keyMember == null) {
            if (persistence.compositeKey == null) errors.add(entityName + ": no key declared; call hasKey(...).");
        } else keyColumn = physicalByMember.get(keyMember.name());
        ColumnReference primaryKey = keyColumn == null ? null : new ColumnReference(entityId, ColumnId.create(storageName, keyColumn));

        String tableName = storageName.substring(storageName.lastIndexOf('.') + 1);
        List<IndexMetadata> indexes = new ArrayList<>();
        for (int i = 0; i < persistence.indexes.size(); i++) {
            List<String> indexColumns = persistence.indexes.get(i).stream().map(m -> physicalByMember.get(m.name())).toList();
            IndexOptions options = persistence.indexOptions.get(i);
            String indexName = options.name() != null ? options.name()
                    : (options.unique() ? "ux_" : "ix_") + tableName + "_" + String.join("_", indexColumns);
            indexes.add(new IndexMetadata(indexName, indexColumns, options.unique(), options.method(), options.operatorClass()));
        }
        addCompositeKeyIndex(persistence, physicalByMember, tableName, indexes);
        List<ForeignKeyMetadata> foreignKeys = persistence.foreignKeys.stream()
                .map(fk -> new ForeignKeyMetadata(fk.name(), fk.columns().stream().map(m -> physicalByMember.get(m.name())).toList(),
                        fk.referencedTable(), fk.referencedColumns(), fk.onDelete(), fk.onUpdate())).toList();
        List<CheckConstraintMetadata> checks = persistence.checks.stream()
                .map(c -> new CheckConstraintMetadata(c.name(), c.expression())).toList();
        entities.add(new EntityMetadata(entityId, entityName, metadata, storageName, List.of(), primaryKey,
                persistence.entityType, false, null, null, indexes, foreignKeys, checks, List.copyOf(persistence.extensions)));
    }

    // ---- composite keys -----------------------------------------------------------------
    //
    // Foundgine entities have one key column. A composite key (usually the foreign keys of a stitching model,
    // which are the keys of the models it stitches) is lowered to an identity surrogate primary key plus a unique
    // index over the composite members. The persistence definition itself is never mutated.

    /** The surrogate key member chosen for a composite key and the identity generation its column gets. */
    private record CompositeKeyLowering(MemberRef surrogate, String identityGeneration) {
        boolean isSurrogate(ColumnDefinition column) {
            return column.member.name().equals(surrogate.name());
        }
    }

    private static final Set<Class<?>> INTEGRAL_KEY_TYPES =
            Set.of(int.class, Integer.class, long.class, Long.class, short.class, Short.class);

    /** Returns null when the storage type has no composite key or the lowering failed (errors are recorded). */
    private CompositeKeyLowering lowerCompositeKey(
            String entityLabel, PersistenceDefinition persistence, MemberRef surrogate, List<ColumnDefinition> columns) {
        List<MemberRef> composite = persistence.compositeKey;
        if (composite == null) return null;
        List<String> names = composite.stream().map(MemberRef::name).toList();
        String described = "composite key (" + String.join(", ", names) + ")";
        if (surrogate == null) {
            errors.add(entityLabel + ": " + described + " needs an identity surrogate key; map an integral member named id"
                    + " or call hasKey(...) with it. Foundgine stores a composite key as an identity primary key plus a"
                    + " unique index over the composite members.");
            return null;
        }
        if (names.contains(surrogate.name())) {
            errors.add(entityLabel + ": surrogate key member '" + surrogate.name() + "' cannot also be part of the "
                    + described + ".");
            return null;
        }
        ColumnDefinition column = null;
        for (ColumnDefinition candidate : columns)
            if (candidate.member.name().equals(surrogate.name())) column = candidate;
        if (column != null && column.identityGeneration != null)
            return new CompositeKeyLowering(surrogate, column.identityGeneration);
        if (column != null && column.defaultExpression != null) {
            errors.add(entityLabel + ": surrogate key member '" + surrogate.name() + "' of the " + described
                    + " has a default expression; an identity column cannot also have a default.");
            return null;
        }
        boolean customType = column != null && column.sqlType != null;
        if (!customType && !INTEGRAL_KEY_TYPES.contains(surrogate.type())) {
            errors.add(entityLabel + ": surrogate key member '" + surrogate.name() + "' of the " + described + " is "
                    + surrogate.type().getSimpleName() + "; an identity key must be int, long or short.");
            return null;
        }
        return new CompositeKeyLowering(surrogate, "BY_DEFAULT");
    }

    /** Adds the unique index over the composite key members unless a unique index on the same columns exists. */
    private static void addCompositeKeyIndex(
            PersistenceDefinition persistence, Map<String, String> physicalByMember, String tableName,
            List<IndexMetadata> indexes) {
        if (persistence.compositeKey == null) return;
        List<String> columns = new ArrayList<>();
        for (MemberRef member : persistence.compositeKey) columns.add(physicalByMember.get(member.name()));
        for (IndexMetadata existing : indexes)
            if (existing.unique() && existing.columns().size() == columns.size()
                    && new HashSet<>(existing.columns()).equals(new HashSet<>(columns))) return;
        indexes.add(new IndexMetadata("ux_" + tableName + "_" + String.join("_", columns), columns, true));
    }

    private static void ensureColumn(List<ColumnDefinition> columns, MemberRef member) {
        for (ColumnDefinition existing : columns)
            if (existing.member.name().equals(member.name())) return;
        columns.add(new ColumnDefinition(member));
    }

    // ---- relationships ----------------------------------------------------------------

    private void compileRelationships(List<ConnectionDefinition> connections) {
        List<ResolvedRelationship> resolved = new ArrayList<>();

        for (ModelDefinition model : context.models.values())
            for (RelationshipDefinition declared : model.relationships)
                resolved.add(
                        new ResolvedRelationship(
                                model.modelType,
                                declared.targetModelType,
                                declared.navigation.name(),
                                declared.name != null ? declared.name : declared.navigation.name(),
                                declared.inverseMember,
                                PropertyReflection.isCollection(declared.navigation.type()),
                                List.copyOf(declared.aliases)));

        // A relationship that names its inverse also defines the inverse navigation, unless the
        // target model declared that navigation itself (an explicit declaration wins).
        for (ModelDefinition model : context.models.values())
            for (RelationshipDefinition declared : model.relationships) {
                if (declared.inverseMember == null) continue;
                boolean exists = false;
                for (ResolvedRelationship r : resolved)
                    if (r.sourceModel == declared.targetModelType && r.member.equals(declared.inverseMember))
                        exists = true;
                if (exists) continue;

                resolved.add(
                        new ResolvedRelationship(
                                declared.targetModelType,
                                model.modelType,
                                declared.inverseMember,
                                declared.inverseName != null ? declared.inverseName : declared.inverseMember,
                                declared.navigation.name(),
                                declared.inverseCollection,
                                List.of()));
            }

        Set<ConnectionDefinition> used = new HashSet<>();

        for (ResolvedRelationship relationship : resolved) {
            String label = relationship.sourceModel.getSimpleName() + "." + relationship.member;
            CompiledEntity source = byModel.get(relationship.sourceModel);
            if (source == null) {
                errors.add(
                        "Relationship "
                                + label
                                + ": "
                                + relationship.sourceModel.getSimpleName()
                                + " has no entity map.");
                continue;
            }
            CompiledEntity target = byModel.get(relationship.targetModel);
            if (target == null) {
                errors.add(
                        "Relationship "
                                + label
                                + ": target "
                                + relationship.targetModel.getSimpleName()
                                + " has no entity map.");
                continue;
            }

            List<ConnectionDefinition> matched = new ArrayList<>();
            List<Direction> directions = new ArrayList<>();
            boolean ambiguous = false;
            for (ConnectionDefinition connection : connections) {
                Direction direction = match(connection, relationship);
                if (direction == Direction.AMBIGUOUS) ambiguous = true;
                else if (direction != Direction.NONE) {
                    matched.add(connection);
                    directions.add(direction);
                }
            }

            if (ambiguous) {
                errors.add(
                        "Relationship "
                                + label
                                + ": a connection with the same model on both ends cannot tell the directions"
                                + " apart; pass the navigation, e.g. hasRelationship("
                                + relationship.sourceModel.getSimpleName()
                                + ".class, "
                                + relationship.targetModel.getSimpleName()
                                + ".class, "
                                + relationship.sourceModel.getSimpleName()
                                + "::get...).");
                continue;
            }
            if (matched.isEmpty()) {
                ConnectionDefinition inferred = inferConnection(relationship, resolved);
                if (inferred != null) {
                    connections.add(inferred);
                    matched.add(inferred);
                    directions.add(match(inferred, relationship));
                }
            }
            if (matched.isEmpty()) {
                errors.add(
                        "Relationship "
                                + label
                                + ": no connection configured and no foreign key found by convention. Add connections.hasRelationship("
                                + relationship.sourceModel.getSimpleName()
                                + ".class, "
                                + relationship.targetModel.getSimpleName()
                                + ".class).using(...).hasForeignKey(...).references(...).");
                continue;
            }
            if (matched.size() > 1) {
                errors.add(
                        "Relationship "
                                + label
                                + ": matched by several connections ("
                                + String.join("; ", matched.stream().map(FoundgineModelCompiler::connectionName).toList())
                                + "); pass a navigation to tell them apart.");
                continue;
            }

            ConnectionDefinition connection = matched.get(0);
            Direction direction = directions.get(0);
            used.add(connection);

            CompiledEntity connectionSource = byModel.get(connection.sourceModel);
            CompiledEntity connectionTarget = byModel.get(connection.targetModel);

            ColumnReference foreignKeyRef =
                    keyRef(connection.foreignKeyOnTarget ? connectionTarget : connectionSource, connection.foreignKey);
            ColumnReference principalRef =
                    keyRef(connection.foreignKeyOnTarget ? connectionSource : connectionTarget, connection.references);

            // Keys always describe each side of the semantic relationship, whichever side
            // physically owns the foreign key.
            ColumnReference connectionSourceKey = connection.foreignKeyOnTarget ? principalRef : foreignKeyRef;
            ColumnReference connectionTargetKey = connection.foreignKeyOnTarget ? foreignKeyRef : principalRef;
            ColumnReference sourceKey = direction == Direction.FORWARD ? connectionSourceKey : connectionTargetKey;
            ColumnReference targetKey = direction == Direction.FORWARD ? connectionTargetKey : connectionSourceKey;

            this.relationships.add(
                    new RelationshipMetadata(
                            RelationshipId.create(source.name, relationship.name),
                            source.id,
                            target.id,
                            relationship.name,
                            sourceKey,
                            targetKey,
                            relationship.collection,
                            relationship.aliases.isEmpty() ? null : relationship.aliases));
        }

        for (ConnectionDefinition connection : connections)
            if (!used.contains(connection))
                errors.add("Connection " + connectionName(connection) + " does not match any semantic relationship.");
    }

    /**
     * Foreign key convention for a relationship with no explicit connection. The principal key is the mapped member
     * {@code id}. A single-valued navigation {@code n} from S to T keeps its key on S, named {@code n + "Id"} or
     * {@code decapitalize(T) + "Id"}; a collection navigation from S to T keeps its key on T, named after T's
     * single-valued navigation back to S ({@code n' + "Id"}) or {@code decapitalize(S) + "Id"}. The first candidate
     * that is a mapped member of the principal key's type wins. Nothing is inferred when the two models are related
     * more than once in either direction, or to themselves; those need an explicit connection naming the navigation.
     */
    private ConnectionDefinition inferConnection(
            ResolvedRelationship relationship, List<ResolvedRelationship> all) {
        Class<?> sourceModel = relationship.sourceModel;
        Class<?> targetModel = relationship.targetModel;
        if (sourceModel == targetModel) return null;

        int forward = 0;
        int backward = 0;
        for (ResolvedRelationship r : all) {
            if (r.sourceModel == sourceModel && r.targetModel == targetModel) forward++;
            if (r.sourceModel == targetModel && r.targetModel == sourceModel) backward++;
        }
        if (forward != 1 || backward > 1) return null;

        CompiledEntity source = byModel.get(sourceModel);
        CompiledEntity target = byModel.get(targetModel);
        if (source == null || target == null) return null;

        List<String> names = new ArrayList<>();
        CompiledEntity foreignKeyOwner;
        CompiledEntity principalOwner;
        if (relationship.collection) {
            for (ResolvedRelationship back : all)
                if (back.sourceModel == targetModel && back.targetModel == sourceModel && !back.collection)
                    names.add(back.member + "Id");
            names.add(PropertyReflection.decapitalize(sourceModel.getSimpleName()) + "Id");
            foreignKeyOwner = target;
            principalOwner = source;
        } else {
            names.add(relationship.member + "Id");
            names.add(PropertyReflection.decapitalize(targetModel.getSimpleName()) + "Id");
            foreignKeyOwner = source;
            principalOwner = target;
        }

        Class<?> principalType = principalOwner.columnTypes.get("id");
        if (principalType == null) return null;

        for (String name : names) {
            Class<?> foreignKeyType = foreignKeyOwner.columnTypes.get(name);
            if (foreignKeyType != null
                    && PropertyReflection.box(foreignKeyType) == PropertyReflection.box(principalType)) {
                ConnectionDefinition inferred = new ConnectionDefinition(sourceModel, targetModel, null);
                inferred.sourceEntity = source.entityType;
                inferred.targetEntity = target.entityType;
                inferred.foreignKeyOnTarget = relationship.collection;
                inferred.foreignKey = new MemberRef(name, foreignKeyType, null);
                inferred.references = new MemberRef("id", principalType, null);
                return inferred;
            }
        }
        return null;
    }

    private static ColumnReference keyRef(CompiledEntity entity, MemberRef member) {
        return new ColumnReference(entity.id, entity.columns.get(member.name()));
    }

    private static Direction match(ConnectionDefinition connection, ResolvedRelationship relationship) {
        boolean forward =
                relationship.sourceModel == connection.sourceModel
                        && relationship.targetModel == connection.targetModel
                        && (connection.navigation == null || connection.navigation.equals(relationship.member));

        boolean reverse =
                relationship.sourceModel == connection.targetModel
                        && relationship.targetModel == connection.sourceModel
                        && (connection.navigation == null
                                || connection.navigation.equals(relationship.oppositeMember));

        if (forward && reverse) return Direction.AMBIGUOUS;
        if (forward) return Direction.FORWARD;
        if (reverse) return Direction.REVERSE;
        return Direction.NONE;
    }

    private static String join(List<String> values) {
        return String.join(", ", values);
    }

    private enum Direction {
        NONE,
        FORWARD,
        REVERSE,
        AMBIGUOUS
    }

    private record ResolvedRelationship(
            Class<?> sourceModel,
            Class<?> targetModel,
            String member,
            String name,
            String oppositeMember,
            boolean collection,
            List<AliasDeclaration> aliases) {}

    private static final class CompiledEntity {
        final Class<?> entityType;
        final String name;
        final EntityId id;
        /** Storage member name to physical column id. */
        final Map<String, ColumnId> columns = new LinkedHashMap<>();
        /** Storage member name to its declared type. */
        final Map<String, Class<?>> columnTypes = new LinkedHashMap<>();

        CompiledEntity(Class<?> entityType, String name, EntityId id) {
            this.entityType = entityType;
            this.name = name;
            this.id = id;
        }
    }
}
