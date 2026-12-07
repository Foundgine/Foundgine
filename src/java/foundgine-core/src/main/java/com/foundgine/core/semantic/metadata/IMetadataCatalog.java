package com.foundgine.core.semantic.metadata;

public interface IMetadataCatalog extends IMetadataProvider {
    Iterable<EntityMetadata> entities();

    Iterable<RelationshipMetadata> relationships();

    /**
     * Hand-authored semantic overlays declared in the fluent model ({@code semanticOverlay} / {@code identityMap}
     * with a body). {@link SemanticModelDiscovery#fromMetadata} applies them to the discovered model. Empty by
     * default, so catalogs that carry no overlays need not implement it.
     */
    default java.util.List<com.foundgine.core.semantic.SemanticModel> semanticOverlays() {
        return java.util.List.of();
    }
}
