package com.foundgine.federation.mutation;

import com.foundgine.federation.sync.PlanException;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** sync/mutation-plan.v1.json, compiled from integration/mutations.yaml. The C# runtime executes the same file. */
public record MutationPlan(Map<String, Object> data) {
    public static final String FILE = "mutation-plan.v1.json";

    public static MutationPlan load(SyncPlan sync) {
        var path = sync.generatedDirectory().resolve(FILE);
        try {
            var data = SyncPlan.map(Json.parse(Files.readString(path, StandardCharsets.UTF_8)));
            if (!sync.fingerprint().equals(data.get("syncPlanFingerprint")))
                throw new PlanException(FILE + " was generated for another sync plan; regenerate both");
            return new MutationPlan(data);
        } catch (IOException e) {
            throw new PlanException("cannot read " + path + ": " + e.getMessage());
        }
    }

    public static boolean declared(SyncPlan sync) { return Files.exists(Path.of(sync.generatedDirectory().toString(), FILE)); }
}
