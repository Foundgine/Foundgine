package com.foundgine.core.semantic.metadata;

import com.foundgine.core.abstractions.*;

import java.util.*;

/** In-memory registry of static metadata. */
public final class MetadataRegistry implements IMetadataCatalog {
    private final Map<EntityId, EntityMetadata> entities = new LinkedHashMap<>();
    private final Map<RelationshipId, RelationshipMetadata> relationships = new LinkedHashMap<>();
    private final Map<ModelId, ModelMetadata> models = new LinkedHashMap<>();
    private final Map<ConnectionId, ConnectionMetadata> connections = new LinkedHashMap<>();
    private final List<ConversionMetadata> conversions = new ArrayList<>();
    private final List<com.foundgine.core.semantic.SemanticModel> semanticOverlays = new ArrayList<>();
    private final Map<IntegrationKey, IntegrationMetadata> integrations = new LinkedHashMap<>();
    private final Map<AuthorizationId, AuthorizationMetadata> authorizations =
            new LinkedHashMap<>();

    @Override
    public Iterable<EntityMetadata> entities() {
        return Collections.unmodifiableCollection(entities.values());
    }

    @Override
    public Iterable<RelationshipMetadata> relationships() {
        return Collections.unmodifiableCollection(relationships.values());
    }

    @Override
    public List<com.foundgine.core.semantic.SemanticModel> semanticOverlays() {
        return Collections.unmodifiableList(semanticOverlays);
    }

    /** Adds a hand-authored semantic overlay that {@link SemanticModelDiscovery#fromMetadata} applies. */
    public void registerSemanticOverlay(com.foundgine.core.semantic.SemanticModel overlay) {
        require(overlay);
        semanticOverlays.add(overlay);
    }

    /**
     * Copies the semantic overlays of {@code source} into this registry, keeping only what this registry's own
     * entities can hold. Call it after the entities and relationships have been registered, for registries that
     * copy a subset of another catalog (an ORM-scoped registry, for example), so the overlays travel with the copy
     * instead of being dropped.
     *
     * <p>An overlay entity is kept when an entity with the same name (case-insensitive) is registered here, so the
     * scoped contract never grows beyond the mapped entities. A relationship is kept only when its target is also in
     * scope, which mirrors how the structural relationships between unmapped entities are left out. A traversal is
     * kept only when its source and every relationship on its path are kept.
     */
    public void registerScopedSemanticOverlays(IMetadataCatalog source) {
        Objects.requireNonNull(source, "source");
        Set<String> names = new HashSet<>();
        Set<EntityId> scopeIds = new HashSet<>();
        for (EntityMetadata e : entities.values()) {
            names.add(e.name().toLowerCase(Locale.ROOT));
            scopeIds.add(e.entityId());
        }
        for (var overlay : source.semanticOverlays()) {
            Map<EntityId, com.foundgine.core.semantic.SemanticEntity> kept = new LinkedHashMap<>();
            Set<EntityId> keptIds = new HashSet<>(scopeIds);
            for (var entity : overlay.entities())
                if (names.contains(entity.name().toLowerCase(Locale.ROOT))) keptIds.add(entity.id());
            Set<com.foundgine.core.abstractions.RelationshipId> keptRelationships = new HashSet<>();
            for (var entity : overlay.entities()) {
                if (!names.contains(entity.name().toLowerCase(Locale.ROOT))) continue;
                var relationships = new ArrayList<com.foundgine.core.semantic.SemanticRelationship>();
                for (var r : entity.relationships())
                    if (keptIds.contains(r.target())) {
                        relationships.add(r);
                        keptRelationships.add(r.id());
                    }
                kept.put(
                        entity.id(),
                        new com.foundgine.core.semantic.SemanticEntity(
                                entity.id(),
                                entity.name(),
                                entity.identity(),
                                entity.fields(),
                                relationships,
                                entity.aliases(),
                                entity.modelType()));
            }
            var traversals = new ArrayList<com.foundgine.core.semantic.SemanticTraversal>();
            for (var t : overlay.traversals())
                if (kept.containsKey(t.source()) && keptRelationships.containsAll(t.path())) traversals.add(t);
            if (!kept.isEmpty()) semanticOverlays.add(new com.foundgine.core.semantic.SemanticModel(kept, traversals));
        }
    }

    /** Registers provider-neutral DB/API integration metadata compiled by Runtime. */
    public void register(IntegrationMetadata metadata) {
        require(metadata);
        IntegrationKey key = new IntegrationKey(metadata.domainName(), metadata.domainVersion());
        if (integrations.putIfAbsent(key, metadata) != null)
            throw new IllegalStateException("Integration '" + metadata.domainName() + "' version '"
                    + metadata.domainVersion() + "' is already registered.");
    }

    public List<IntegrationMetadata> integrationMetadatas() {
        return List.copyOf(integrations.values());
    }

    public IntegrationMetadata getIntegrationMetadata(String domainName, String domainVersion) {
        return requireGet(integrations, new IntegrationKey(domainName, domainVersion), "Integration");
    }

    public boolean tryGetIntegrationMetadata(String domainName, String domainVersion) {
        return integrations.containsKey(new IntegrationKey(domainName, domainVersion));
    }

    private record IntegrationKey(String domainName, String domainVersion) {}

    public Iterable<ModelMetadata> models() {
        return Collections.unmodifiableCollection(models.values());
    }

    public Iterable<ConnectionMetadata> connections() {
        return Collections.unmodifiableCollection(connections.values());
    }

    public Iterable<ConversionMetadata> conversions() {
        return Collections.unmodifiableList(conversions);
    }

    public Iterable<AuthorizationMetadata> authorizations() {
        return Collections.unmodifiableCollection(authorizations.values());
    }

    public void register(EntityMetadata metadata) {
        require(metadata);
        entities.put(metadata.entityId(), metadata);
    }

    public void register(RelationshipMetadata metadata) {
        require(metadata);
        relationships.put(metadata.id(), metadata);
    }

    public void register(ModelMetadata metadata) {
        require(metadata);
        models.put(metadata.id(), metadata);
    }

    public void register(ConnectionMetadata metadata) {
        require(metadata);
        connections.put(metadata.id(), metadata);
    }

    public void register(AuthorizationMetadata metadata) {
        require(metadata);
        authorizations.put(metadata.id(), metadata);
    }

    public void register(ConversionMetadata conversion) {
        require(conversion);
        if (conversions.stream()
                .anyMatch(
                        x ->
                                x.sourceType() == conversion.sourceType()
                                        && x.targetType() == conversion.targetType()))
            throw new IllegalStateException(
                    "Duplicate Foundgine conversion "
                            + conversion.sourceType()
                            + " -> "
                            + conversion.targetType()
                            + ".");
        conversions.add(conversion);
    }

    public boolean tryGet(EntityId id) {
        return entities.containsKey(id);
    }

    public EntityMetadata get(EntityId id) {
        return requireGet(entities, id, "Entity");
    }

    @Override
    public EntityMetadata getEntity(EntityId id) {
        return get(id);
    }

    public boolean tryGet(ModelId id) {
        return models.containsKey(id);
    }

    public ModelMetadata get(ModelId id) {
        return requireGet(models, id, "Model");
    }

    @Override
    public ModelMetadata getModel(ModelId id) {
        return get(id);
    }

    public boolean tryGet(ConnectionId id) {
        return connections.containsKey(id);
    }

    public ConnectionMetadata get(ConnectionId id) {
        return requireGet(connections, id, "Connection");
    }

    @Override
    public ConnectionMetadata getConnection(ConnectionId id) {
        return get(id);
    }

    public boolean tryGet(RelationshipId id) {
        return relationships.containsKey(id);
    }

    public RelationshipMetadata get(RelationshipId id) {
        return requireGet(relationships, id, "Relationship");
    }

    @Override
    public RelationshipMetadata getRelationship(RelationshipId id) {
        return get(id);
    }

    @Override
    public AuthorizationMetadata getAuthorization(AuthorizationId id) {
        return requireGet(authorizations, id, "Authorization");
    }

    @Override
    public ConversionMetadata findConversion(Class<?> sourceType, Class<?> targetType) {
        return conversions.stream()
                .filter(x -> x.sourceType() == sourceType && x.targetType() == targetType)
                .findFirst()
                .orElse(null);
    }

    private static void require(Object value) {
        Objects.requireNonNull(value);
    }

    private static <K, V> V requireGet(Map<K, V> map, K key, String kind) {
        V value = map.get(key);
        if (value == null)
            throw new NoSuchElementException(kind + " " + key + " was not registered.");
        return value;
    }
}
