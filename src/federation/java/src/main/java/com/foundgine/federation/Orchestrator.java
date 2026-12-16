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
    private final CallerClaimsResolver callerClaimsResolver;

    public Orchestrator(Definitions.Federation federation, List<DomainEndpoint> endpoints) {
        this(federation, endpoints, DomainEndpoint.developmentCallerResolver(federation));
    }

    /** Production hosts inject their trusted identity-provider resolver; each endpoint still validates independently. */
    public Orchestrator(Definitions.Federation federation, List<DomainEndpoint> endpoints, CallerClaimsResolver callerClaimsResolver) {
        this.federation = federation;
        this.endpoints = DomainEndpoint.byDomain(endpoints);
        this.callerClaimsResolver = callerClaimsResolver;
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
                var metadata = endpoint.metadata();
                if (!d.name().equals(metadata.domain())) diagnostics.add(d.name() + ": metadata domain identity mismatch");
                else if (!d.version().equals(metadata.version())) diagnostics.add(d.name() + ": metadata version mismatch");
                else if (d.fingerprint().equalsIgnoreCase(metadata.fingerprint())) available.add(d.name());
                else diagnostics.add(d.name() + ": metadata fingerprint mismatch");
            } catch (RuntimeException e) { diagnostics.add(d.name() + ": unavailable (" + e.getMessage() + ")"); }
        }
        return available;
    }

    /** Tasks each workflow is processing in this process; the router reads it to pick the least busy route. */
    public final Router.InFlightLoad load = new Router.InFlightLoad();

    /** Asks a workflow by name, or an entry by name: the entry plans every route and runs the least busy one able to process the intent. */
    public Outcome ask(String name, String intent, String bearerToken, String asOf) {
        var diagnostics = new ArrayList<String>();
        var entry = federation.entry(name);
        if (entry != null) {
            var decision = Router.route(federation, entry, intent, discover(diagnostics), load::running);
            if (!decision.routed()) return new Outcome(decision.status(), decision.message(), decision.plan(), List.of(), List.copyOf(diagnostics));
            return execute(federation.workflow(decision.workflow()), decision.plan(), bearerToken, asOf, diagnostics);
        }
        var workflow = federation.workflow(name);
        if (workflow == null) throw new IllegalArgumentException("Unknown workflow " + name);
        var plan = Planner.plan(federation, workflow, intent, discover(diagnostics));
        if (!plan.planned()) return new Outcome(plan.status(), plan.message(), plan, List.of(), List.copyOf(diagnostics));
        return execute(workflow, plan, bearerToken, asOf, diagnostics);
    }

    private Outcome execute(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow workflow,
                            Planner.Result plan, String bearerToken, String asOf, List<String> diagnostics) {
        try (var counted = load.begin(workflow.name())) {
            return executeCounted(workflow, plan, bearerToken, asOf, diagnostics);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Outcome executeCounted(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow workflow,
                                   Planner.Result plan, String bearerToken, String asOf, List<String> diagnostics) {

        // Fail closed before any domain call: the caller's trusted claims must cover every planned step.
        var claims = callerClaimsResolver.resolveClaims(bearerToken);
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
                if (!response.domain().equals(step.domain()) || !response.capability().equals(step.capability())
                        || !response.fingerprint().equalsIgnoreCase(step.metadataFingerprint()))
                    throw new IllegalStateException(step.domain() + " answered with a domain, capability or metadata fingerprint different from the plan pinned");
                var ids = new LinkedHashSet<String>();
                for (var row : response.rows()) {
                    ids.add(row.identity());
                    var target = values.computeIfAbsent(row.identity(), k -> new HashMap<>());
                    row.values().forEach((k, v) -> target.put(step.domain() + "." + step.capability() + "." + k, v));
                }
                if (universe == null) universe = List.copyOf(ids); else matched.add(ids);
            }
        } catch (DomainAccessDeniedException e) {
            return new Outcome("DENIED", e.getMessage(), plan, List.of(), List.copyOf(diagnostics));
        }
        var workflow2 = workflow;
        var ran = plan.steps().stream().map(s -> s.domain() + "." + s.capability()).toList();
        var rows = new ArrayList<Map<String, Object>>();
        for (var identity : new TreeSet<>(universe)) {
            if (!matched.stream().allMatch(s -> s.contains(identity))) continue;
            var row = new LinkedHashMap<String, Object>();
            for (var field : workflow2.outputFields()) {
                if (field.from().equals("identity")) { row.put(field.name(), identity); continue; }
                var source = field.from().substring(0, field.from().lastIndexOf('.'));
                if (ran.contains(source)) row.put(field.name(), values.get(identity).get(field.from()));
            }
            rows.add(row);
        }
        return new Outcome("COMPLETED", rows.size() + " " + workflow.outputEntity() + " row(s).", plan, List.copyOf(rows), List.copyOf(diagnostics));
    }
}
