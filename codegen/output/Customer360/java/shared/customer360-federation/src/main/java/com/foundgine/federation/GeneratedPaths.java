package com.foundgine.federation;

import java.nio.file.Files;
import java.nio.file.Path;

/** Locates the YAML definitions and the generated sync plan next to the generated solution, or in this repository. Generated; do not edit. */
public final class GeneratedPaths {
    private GeneratedPaths() {}

    private static Path find(String... candidates) {
        for (var start : new Path[] { Path.of("").toAbsolutePath() }) {
            for (Path dir = start; dir != null; dir = dir.getParent()) {
                for (var candidate : candidates) {
                    var path = dir.resolve(candidate);
                    if (Files.exists(path)) return path;
                }
            }
        }
        return null;
    }

    /** The definitions root (the folder holding integration/enterprise.yaml). */
    public static String definitions() {
        var marker = find("definitions/integration/enterprise.yaml", "codegen/input/Customer360/definitions/integration/enterprise.yaml", "codegen/input/Customer360/definitions/integration/enterprise.yaml");
        return marker == null ? "definitions" : marker.getParent().getParent().toString();
    }

    /** The generated sync plan (sync/sync-plan.v1.json beside the solution, or in codegen/output/ of this repository). */
    public static String syncPlan() {
        var plan = find("sync/sync-plan.v1.json", "codegen/output/Customer360/sync/sync-plan.v1.json");
        return plan == null ? "sync/sync-plan.v1.json" : plan.toString();
    }
}
