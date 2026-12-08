package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata.RelationshipMetadata;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Joins already authorized, already projected rows from two sources along a declared relationship.
 * This stage never reads data and never widens access: it only combines the rows it is given, so row and field
 * visibility remain decided by the per-source engine executions that produced them.
 */
public final class FoundgineYamlRelationshipStitcher {
    private FoundgineYamlRelationshipStitcher() {}

    /**
     * Returns copies of the parent rows with the matching child rows attached under the relationship name:
     * a list for a many relationship, a single row or null for a one relationship. A null join key never matches.
     * A one relationship that matches more than one child fails closed instead of choosing arbitrarily.
     */
    public static List<Map<String, Object>> stitch(List<Map<String, Object>> parents, List<Map<String, Object>> children,
            RelationshipMetadata relationship) {
        Objects.requireNonNull(parents, "parents");
        Objects.requireNonNull(children, "children");
        Objects.requireNonNull(relationship, "relationship");
        if (relationship.sourceProperty() == null || relationship.targetProperty() == null)
            throw new IllegalStateException("Relationship '" + relationship.name() + "' requires sourceProperty and targetProperty.");

        Map<Object, List<Map<String, Object>>> index = new HashMap<>();
        for (Map<String, Object> child : children) {
            Object key = child.get(relationship.targetProperty());
            if (key != null) index.computeIfAbsent(key, k -> new ArrayList<>()).add(child);
        }

        List<Map<String, Object>> result = new ArrayList<>(parents.size());
        for (Map<String, Object> parent : parents) {
            Map<String, Object> stitched = new LinkedHashMap<>(parent);
            Object key = parent.get(relationship.sourceProperty());
            List<Map<String, Object>> matches = key == null ? null : index.get(key);
            if (relationship.many()) {
                stitched.put(relationship.name(), matches == null ? List.of() : List.copyOf(matches));
            } else if (matches != null && matches.size() > 1) {
                throw new IllegalStateException("Relationship '" + relationship.name()
                        + "' is declared as one but matched " + matches.size() + " rows.");
            } else {
                stitched.put(relationship.name(), matches == null || matches.isEmpty() ? null : matches.get(0));
            }
            result.add(stitched);
        }
        return result;
    }
}
