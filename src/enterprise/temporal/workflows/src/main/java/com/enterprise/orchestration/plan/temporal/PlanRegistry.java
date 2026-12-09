package com.enterprise.orchestration.plan.temporal;

import com.enterprise.orchestration.plan.Json;
import com.enterprise.orchestration.plan.PlanHooks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The native plans a worker hosts, and the hooks of each. A dynamic workflow needs a no-argument constructor, so the registry is
 * process-wide: {@link #install} it once at worker start, before the first workflow task. The plans are the IR the generator wrote
 * (generated/workflow-ir.v1.json); hooks are created per workflow execution because a hook instance may hold per-execution state.
 */
public final class PlanRegistry {
    private static volatile PlanRegistry current;

    private final Map<String, Map<String, Object>> plans = new HashMap<>();
    private final Map<String, Supplier<PlanHooks>> hooks = new HashMap<>();

    @SuppressWarnings("unchecked")
    public static PlanRegistry fromIr(Path irFile, Map<String, Supplier<PlanHooks>> hookFactories) throws java.io.IOException {
        var r = new PlanRegistry();
        for (var w : (List<Object>) Json.parseObject(Files.readString(irFile)).get("workflows")) {
            var plan = (Map<String, Object>) w;
            var name = (String) plan.get("name");
            if (hookFactories.containsKey(name)) { r.plans.put(name, plan); r.hooks.put(name, hookFactories.get(name)); }
        }
        for (var name : hookFactories.keySet())
            if (!r.plans.containsKey(name)) throw new IllegalArgumentException("'" + name + "' is not a native plan in " + irFile);
        return r;
    }

    public static void install(PlanRegistry registry) { current = registry; }

    static PlanRegistry current() {
        var r = current;
        if (r == null) throw new IllegalStateException("PlanRegistry.install must run before a plan workflow starts");
        return r;
    }

    /** The task queue the plan declares; a worker hosts a plan only on that queue. */
    public String taskQueue(String type) { return (String) plan(type).get("taskQueue"); }

    Map<String, Object> plan(String type) {
        var p = plans.get(type);
        if (p == null) throw new IllegalStateException("No native plan registered for workflow type '" + type + "'");
        return p;
    }

    PlanHooks hooks(String type) { return hooks.get(type).get(); }
}
