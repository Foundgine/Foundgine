package com.foundgine.federation;

import com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Planning step behind a federation entry. Every route is planned against the intent; the routes that can process it
 * are the candidates. The winner is chosen in this order: the least busy (availability), then the shallowest plan
 * (closest to the domains), then the route listed first. A candidate whose load is unknown never beats one whose
 * load is known.
 * Pure: callers supply the load, so it runs before Temporal starts anything. Mirrors the C# {@code FederatedRouter}.
 */
public final class Router {
    private Router() {}

    /**
     * A workflow that can process the intent: the tasks it is processing right now ({@code null} = unknown) and the
     * depth of its plan, the longest dependency chain of steps between the subject and the domains (fewer = closer).
     */
    public record Candidate(String workflow, Integer running, int depth, Planner.Result plan) {}

    /** The chosen workflow and its plan, or the reason no route can process the intent. */
    public record Decision(String status, String message, String workflow, Planner.Result plan, List<Candidate> candidates) {
        public Decision { candidates = List.copyOf(candidates); }
        public boolean routed() { return workflow != null; }
    }

    public static Decision route(Definitions.Federation federation, FederatedEntry entry, String intent,
                                 Set<String> availableDomains, Function<String, Integer> running) {
        var plans = new ArrayList<Map.Entry<String, Planner.Result>>();
        for (var name : entry.routes()) {
            var workflow = federation.workflow(name);
            if (workflow == null) throw new IllegalStateException("Entry '" + entry.name() + "' routes to unknown workflow '" + name + "'.");
            plans.add(Map.entry(name, Planner.plan(federation, workflow, intent, availableDomains)));
        }
        var able = plans.stream().filter(p -> p.getValue().planned()).toList();
        if (able.isEmpty()) {
            // Surface a clarification if any route asked for one; otherwise the first route's explanation.
            var reported = plans.stream().filter(p -> p.getValue().status().equals("NEEDS_CLARIFICATION")).findFirst().orElse(plans.get(0)).getValue();
            return new Decision(reported.status(), reported.message(), null, reported, List.of());
        }
        // Load is only read when there is a real choice to make.
        var candidates = new ArrayList<Candidate>();
        for (var p : able) candidates.add(new Candidate(p.getKey(), able.size() == 1 ? null : running.apply(p.getKey()), depth(p.getValue()), p.getValue()));
        var chosen = choose(candidates);
        return new Decision("ROUTED", "Routed to '" + chosen.workflow() + "'.", chosen.workflow(), chosen.plan(), candidates);
    }

    /** Least busy, then shallowest plan, then the earliest candidate (candidates are in route order). */
    public static Candidate choose(List<Candidate> candidates) {
        var chosen = candidates.get(0);
        for (var candidate : candidates.subList(1, candidates.size()))
            if (better(candidate, chosen)) chosen = candidate; // strict: a full tie keeps the earlier route
        return chosen;
    }

    private static boolean better(Candidate candidate, Candidate chosen) {
        int load = Integer.compare(candidate.running() == null ? Integer.MAX_VALUE : candidate.running(),
                chosen.running() == null ? Integer.MAX_VALUE : chosen.running());
        if (load != 0) return load < 0;
        return candidate.depth() < chosen.depth();
    }

    /** Longest chain of dependent steps in the plan; a plan whose steps all hit domains directly has depth 1. */
    public static int depth(Planner.Result plan) {
        var byId = new java.util.HashMap<String, Planner.Step>();
        for (var step : plan.steps()) byId.put(step.id(), step);
        var memo = new java.util.HashMap<String, Integer>();
        int deepest = 0;
        for (var step : plan.steps()) deepest = Math.max(deepest, visit(step, byId, memo, new java.util.HashSet<>()));
        return deepest;
    }

    private static int visit(Planner.Step step, Map<String, Planner.Step> byId, Map<String, Integer> memo, Set<String> path) {
        var known = memo.get(step.id());
        if (known != null) return known;
        if (!path.add(step.id())) return 1; // a cycle is rejected by the planner; never loop here
        int deepest = 0;
        for (var dependency : step.dependsOn()) {
            var parent = byId.get(dependency);
            if (parent != null) deepest = Math.max(deepest, visit(parent, byId, memo, path));
        }
        path.remove(step.id());
        memo.put(step.id(), deepest + 1);
        return deepest + 1;
    }

    /** Counts the tasks a workflow is processing in this process (default load source for in-process hosts). */
    public static final class InFlightLoad {
        private final ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();

        public int running(String workflow) { return counts.getOrDefault(workflow, 0); }

        public AutoCloseable begin(String workflow) {
            counts.merge(workflow, 1, Integer::sum);
            var done = new AtomicBoolean();
            return () -> { if (done.compareAndSet(false, true)) counts.merge(workflow, -1, (a, b) -> Math.max(0, a + b)); };
        }
    }
}
