package com.enterprise.orchestration.plan;

import java.util.Map;

/** Workflow-side pure functions a plan may call (`kind: call`). They must be deterministic and perform no I/O. */
public interface PlanHooks {
    Object call(String hook, Object args);

    PlanHooks NONE = (hook, args) -> { throw new PlanError("No hook '" + hook + "' is registered"); };

    static PlanHooks of(Map<String, java.util.function.Function<Object, Object>> hooks) {
        return (hook, args) -> {
            var f = hooks.get(hook);
            if (f == null) throw new PlanError("No hook '" + hook + "' is registered");
            return f.apply(args);
        };
    }
}
