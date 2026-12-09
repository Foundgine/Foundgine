package com.foundgine.federation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Unified intent orchestrator: discovers available domains (pinned fingerprints), plans, pre-checks authorization
 * for every step before any domain is called, executes the steps through each domain's own boundary, and composes
 * the result on the shared identity.
 */
public final class Orchestrator {
    private final Definitions.Federation federation;
    private final Map<String, DomainEndpoint> endpoints;

    public Orchestrator(Definitions.Federation federation, List<DomainEndpoint> endpoints) {
        this.federation = federation;
        this.endpoints = DomainEndpoint.byDomain(endpoints);
    }

    public record Outcome(String status, String message, Planner.Result plan, List<Map<String, Object>> rows, List<String> diagnostics) {
        public List<String> domains() {
            return plan == null ? List.of() : List.copyOf(new TreeSet<>(plan.steps().stream().map(Planner.Step::domain).toList()));
        }
    }

    /** Discovery: a domain is available only if it answers and its live fingerprint equals the pinned definition. */
    public Set<String> discover(List<String> diagnostics) {
        var available = new LinkedHashSet<String>();
        for (var d : federation.domains()) {
            var endpoint = endpoints.get(d.name());
            if (endpoint == null) { diagnostics.add(d.name() + ": no endpoint"); continue; }
            try {
                var live = endpoint.fingerprint();
                if (d.fingerprint().equalsIgnoreCase(live)) available.add(d.name());
                else diagnostics.add(d.name() + ": metadata fingerprint mismatch");
            } catch (RuntimeException e) { diagnostics.add(d.name() + ": unavailable (" + e.getMessage() + ")"); }
        }
        return available;
    }

    public Outcome ask(String workflowName, String intent, String bearerToken, String asOf) {
        var diagnostics = new ArrayList<String>();
        var workflow = federation.workflow(workflowName);
        if (workflow == null) throw new IllegalArgumentException("Unknown workflow " + workflowName);
        var plan = Planner.plan(federation, workflow, intent, discover(diagnostics));
        if (!plan.planned()) return new Outcome(plan.status(), plan.message(), plan, List.of(), List.copyOf(diagnostics));

        // Fail closed before any domain call: the caller's trusted claims must cover every planned step.
        var caller = bearerToken == null ? null : federation.callerByToken(bearerToken);
        var claims = caller == null ? Set.<String>of() : Set.copyOf(caller.claims());
        var denied = plan.steps().stream().filter(s -> !claims.containsAll(s.requiredClaims()))
                .map(s -> s.domain() + "." + s.capability()).toList();
        if (!denied.isEmpty())
            return new Outcome("DENIED", "The caller is not authorized for: " + String.join(", ", denied) + ".", plan, List.of(), List.copyOf(diagnostics));

        var values = new HashMap<String, Map<String, Object>>(); // identity -> "domain.capability.measure" -> value
        List<String> universe = null;
        var matched = new ArrayList<Set<String>>();
        try {
            for (var step : plan.steps()) {
                var endpoint = endpoints.get(step.domain());
                var response = endpoint.execute(step.capability(), universe, asOf, bearerToken);
                if (!response.fingerprint().equalsIgnoreCase(step.metadataFingerprint()))
                    throw new IllegalStateException(step.domain() + " answered with different metadata than the plan pinned");
                var ids = new LinkedHashSet<String>();
                for (var row : response.rows()) {
                    ids.add(row.identity());
                    var target = values.computeIfAbsent(row.identity(), k -> new HashMap<>());
                    row.values().forEach((k, v) -> target.put(step.domain() + "." + step.capability() + "." + k, v));
                }
                if (universe == null) universe = List.copyOf(ids); else matched.add(ids);
            }
        } catch (MemoryDomain.DeniedException e) {
            return new Outcome("DENIED", e.getMessage(), plan, List.of(), List.copyOf(diagnostics));
        }
        var workflow2 = workflow;
        var ran = plan.steps().stream().map(s -> s.domain() + "." + s.capability()).toList();
        var rows = new ArrayList<Map<String, Object>>();
        for (var identity : new TreeSet<>(universe)) {
            if (!matched.stream().allMatch(s -> s.contains(identity))) continue;
            var row = new LinkedHashMap<String, Object>();
            for (var field : workflow2.fields()) {
                if (field.from().equals("identity")) { row.put(field.name(), identity); continue; }
                var source = field.from().substring(0, field.from().lastIndexOf('.'));
                if (ran.contains(source)) row.put(field.name(), values.get(identity).get(field.from()));
            }
            rows.add(row);
        }
        return new Outcome("COMPLETED", rows.size() + " " + workflow.outputEntity() + " row(s).", plan, List.copyOf(rows), List.copyOf(diagnostics));
    }
}
