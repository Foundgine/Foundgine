package com.enterprise.orchestration.plan.temporal;

import com.enterprise.orchestration.NegotiationHooks;
import com.enterprise.orchestration.fulfilment.StitchHooks;
import com.enterprise.orchestration.plan.PlanHooks;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The switch that lets a worker host a workflow from its generated plan instead of its handwritten class. Off by default: with
 * {@code FOUNDGINE_NATIVE_PLANS} unset or empty nothing changes. When it names workflow types (comma separated), the handwritten
 * implementation of each is left unregistered and {@link PlanWorkflow} serves that type from the plan; a starter cannot tell the
 * difference because the workflow type, signals and queries keep their names. A type that is not a handwritten workflow of this
 * worker, or whose plan belongs to another task queue, stops the worker at start rather than silently serving nothing.
 */
public final class NativePlans {
    private NativePlans() {}

    /** The workflow types named in the environment value (blank means none). */
    public static Set<String> requested(String value) {
        var out = new LinkedHashSet<String>();
        if (value != null) for (var part : value.split(",")) if (!part.isBlank()) out.add(part.trim());
        return out;
    }

    /** Hooks of every plan this worker can host natively; plans without hooks get none. */
    public static Map<String, Supplier<PlanHooks>> hooksFor(Set<String> types) {
        var out = new LinkedHashMap<String, Supplier<PlanHooks>>();
        for (var t : types) {
            out.put(t, switch (t) {
                case "BotNegotiationWorkflow" -> NegotiationHooks::new;
                case "CustomerFulfilmentWorkflow" -> StitchHooks::new;
                default -> () -> PlanHooks.NONE;
            });
        }
        return out;
    }

    /** The handwritten implementations that stay registered: all except those whose workflow type runs natively. */
    public static List<Class<?>> handwritten(List<Class<?>> impls, Set<String> nativeTypes, PlanRegistry registry, String queue) {
        var remaining = new ArrayList<Class<?>>(impls);
        for (var type : nativeTypes) {
            var impl = impls.stream().filter(c -> type.equals(workflowType(c))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("FOUNDGINE_NATIVE_PLANS names '" + type + "', which is not a handwritten workflow of this worker"));
            if (!queue.equals(registry.taskQueue(type)))
                throw new IllegalArgumentException("Plan '" + type + "' belongs to task queue '" + registry.taskQueue(type) + "', not '" + queue + "'");
            remaining.remove(impl);
        }
        return remaining;
    }

    /** The workflow type an implementation class serves: the {@code @WorkflowMethod} name of its {@code @WorkflowInterface}. */
    static String workflowType(Class<?> impl) {
        for (var iface : impl.getInterfaces()) {
            if (!iface.isAnnotationPresent(WorkflowInterface.class)) continue;
            for (var m : iface.getMethods()) {
                var wm = m.getAnnotation(WorkflowMethod.class);
                if (wm != null) return wm.name().isEmpty() ? m.getName().substring(0, 1).toUpperCase() + m.getName().substring(1) : wm.name();
            }
        }
        return null;
    }
}
