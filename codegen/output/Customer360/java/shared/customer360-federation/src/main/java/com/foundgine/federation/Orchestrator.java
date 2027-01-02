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

    /** What one domain knew about the subjects it was asked about. {@code recognised} is null when it keeps no register. */
    public record DomainRecognition(String domain, int asked, Integer recognised, List<String> unrecognised) {}

    /** {@code coverage} has one entry per domain joined onto the subject's domain. */
    public record Outcome(String status, String message, Planner.Result plan, List<Map<String, Object>> rows, List<String> diagnostics, String nextCursor,
                          List<DomainRecognition> coverage) {
        public Outcome(String status, String message, Planner.Result plan, List<Map<String, Object>> rows, List<String> diagnostics, String nextCursor) {
            this(status, message, plan, rows, diagnostics, nextCursor, List.of());
        }
        public Outcome(String status, String message, Planner.Result plan, List<Map<String, Object>> rows, List<String> diagnostics) {
            this(status, message, plan, rows, diagnostics, null);
        }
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
        return ask(name, intent, bearerToken, asOf, null, null);
    }

    public static final int DEFAULT_PAGE_SIZE = 100;
    public static final int MAXIMUM_PAGE_SIZE = 1000;

    /** A record listing returns {@code pageSize} rows; pass the outcome's nextCursor back for the next page. */
    public Outcome ask(String name, String intent, String bearerToken, String asOf, Integer pageSize, String cursor) {
        if (pageSize != null && (pageSize < 1 || pageSize > MAXIMUM_PAGE_SIZE))
            throw new IllegalArgumentException("page size must be 1-" + MAXIMUM_PAGE_SIZE);
        var diagnostics = new ArrayList<String>();
        var entry = federation.entry(name);
        if (entry != null) {
            var decision = Router.route(federation, entry, intent, discover(diagnostics), load::running);
            if (!decision.routed()) return refused(decision.status(), decision.message(), decision.plan(), bearerToken, diagnostics);
            return execute(federation.workflow(decision.workflow()), decision.plan(), bearerToken, asOf, diagnostics, pageSize, cursor);
        }
        var workflow = federation.workflow(name);
        if (workflow == null) throw new IllegalArgumentException("Unknown workflow " + name);
        var plan = Planner.plan(federation, workflow, intent, discover(diagnostics));
        if (!plan.planned()) return refused(plan.status(), plan.message(), plan, bearerToken, diagnostics);
        return execute(workflow, plan, bearerToken, asOf, diagnostics, pageSize, cursor);
    }

    // Nothing runs either way. A refused plan that names steps says DENIED to a caller who could not have run them.
    private Outcome refused(String status, String message, Planner.Result plan, String bearerToken, List<String> diagnostics) {
        if (status.equals("UNSUPPORTED") && plan != null && !plan.steps().isEmpty()) {
            var claims = callerClaimsResolver.resolveClaims(bearerToken);
            var denied = plan.steps().stream().filter(s -> !claims.containsAll(s.requiredClaims()))
                    .map(s -> s.domain() + "." + s.capability()).toList();
            if (!denied.isEmpty())
                return new Outcome("DENIED", "The caller is not authorized for: " + String.join(", ", denied) + ".", plan, List.of(), List.copyOf(diagnostics));
        }
        return new Outcome(status, message, plan, List.of(), List.copyOf(diagnostics));
    }

    private Outcome execute(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow workflow,
                            Planner.Result plan, String bearerToken, String asOf, List<String> diagnostics, Integer pageSize, String cursor) {
        if (cursor != null && (!plan.records() || plan.summary() != null)) throw new IllegalArgumentException("Only a record listing takes a cursor.");
        try (var counted = load.begin(workflow.name())) {
            return executeCounted(workflow, plan, bearerToken, asOf, diagnostics, pageSize == null ? DEFAULT_PAGE_SIZE : pageSize, cursor);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Outcome executeCounted(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow workflow,
                                   Planner.Result plan, String bearerToken, String asOf, List<String> diagnostics, int size, String cursor) {
        var after = plan.records() ? position(listing(plan, asOf), cursor) : null;

        // Fail closed before any domain call: the caller's trusted claims must cover every planned step.
        // A resolver that reports no tenant is left to the domain, which refuses to read without one.
        var tenant = federation.tenants().isEmpty() ? null : callerClaimsResolver.resolve(bearerToken).tenant();
        if (tenant != null && !federation.admitsTenant(tenant))
            return new Outcome("DENIED", "The caller's tenant is not recognised.", plan, List.of(), List.copyOf(diagnostics));

        var claims = callerClaimsResolver.resolveClaims(bearerToken);
        var denied = plan.steps().stream().filter(s -> !claims.containsAll(s.requiredClaims()))
                .map(s -> s.domain() + "." + s.capability()).toList();
        if (!denied.isEmpty())
            return new Outcome("DENIED", "The caller is not authorized for: " + String.join(", ", denied) + ".", plan, List.of(), List.copyOf(diagnostics));

        if (plan.records() && plan.summary() != null) return summarize(plan, bearerToken, asOf, diagnostics);

        var values = new HashMap<String, Map<String, Object>>(); // identity -> "domain.capability.measure" -> value
        List<String> universe = null;
        var matched = new ArrayList<Set<String>>();
        var registers = new HashMap<String, Set<String>>(); // domain -> subjects it knows
        var unknown = new HashMap<String, Set<String>>(); // domain -> subjects it does not
        try {
            for (var step : plan.steps()) {
                var endpoint = endpoints.get(step.domain());
                var response = plan.records()
                        ? plan.filters().isEmpty() ? endpoint.executePage(step.capability(), asOf, bearerToken, after, size + 1)
                                : endpoint.executeFiltered(step.capability(), asOf, bearerToken, after, size + 1, plan.filters())
                        : endpoint.execute(step.capability(), universe, asOf, bearerToken);
                if (!response.domain().equals(step.domain()) || !response.capability().equals(step.capability())
                        || !response.fingerprint().equalsIgnoreCase(step.metadataFingerprint()))
                    throw new IllegalStateException(step.domain() + " answered with a domain, capability or metadata fingerprint different from the plan pinned");
                if (universe != null && federation.domain(step.domain()).identityRegister() != null) {
                    // A host that should report recognition and does not must not read as "knows nobody is missing".
                    if (response.recognised() == null) throw new IllegalStateException(step.domain() + " did not report which identities it recognises");
                    var all = registers.computeIfAbsent(step.domain(), k -> new java.util.HashSet<>());
                    all.addAll(response.recognised());
                    response.rows().forEach(r -> all.add(r.identity())); // a returned row is evidence too
                    unknown.put(step.domain(), universe.stream().filter(i -> !all.contains(i)).collect(java.util.stream.Collectors.toSet()));
                }
                var ids = new LinkedHashSet<String>();
                for (var row : response.rows()) {
                    if (plan.threshold() != null && plan.threshold().stepId().equals(step.id()) && !meets(row.values(), plan.threshold())) continue;
                    ids.add(row.identity());
                    var target = values.computeIfAbsent(row.identity(), k -> new HashMap<>());
                    row.values().forEach((k, v) -> target.put(step.domain() + "." + step.capability() + "." + k, v));
                }
                if (universe == null) universe = List.copyOf(ids); else matched.add(ids);
            }
        } catch (DomainAccessDeniedException e) {
            return new Outcome("DENIED", e.getMessage(), plan, List.of(), List.copyOf(diagnostics));
        }
        if (plan.records()) {
            // One row per record, holding only the fields the listing publishes.
            var step = plan.steps().get(0);
            var keys = new TreeSet<>(universe).stream().filter(k -> after == null || k.compareTo(after) > 0).toList();
            var listed = new ArrayList<Map<String, Object>>();
            for (var key : keys.subList(0, Math.min(size, keys.size()))) {
                var row = new LinkedHashMap<String, Object>();
                for (var measure : federation.domain(step.domain()).capability(step.capability()).measures()) {
                    var source = step.domain() + "." + step.capability() + "." + measure.name();
                    if (values.get(key).containsKey(source)) row.put(measure.name(), values.get(key).get(source));
                }
                listed.add(row);
            }
            var next = keys.size() <= size ? null : java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                    (listing(plan, asOf) + "\n" + keys.get(size - 1)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new Outcome("COMPLETED", listed.size() + " record(s).", plan, List.copyOf(listed), List.copyOf(diagnostics), next);
        }
        var workflow2 = workflow;
        var ran = plan.steps().stream().filter(s -> !s.excluded()).map(s -> s.domain() + "." + s.capability()).toList();
        var rows = new ArrayList<Map<String, Object>>();
        for (var identity : new TreeSet<>(universe)) {
            // matched[i] belongs to step i + 1; an excluded step keeps only the subjects it did not return.
            // An alternative step needs only one of its group to match; every other step must.
            var either = java.util.stream.IntStream.range(0, matched.size()).filter(i -> plan.steps().get(i + 1).alternative())
                    .mapToObj(matched::get).toList();
            boolean keep = plan.any() ? matched.stream().anyMatch(s -> s.contains(identity))
                    : java.util.stream.IntStream.range(0, matched.size()).allMatch(i -> (plan.summary() != null && plan.summary().stepId().equals(plan.steps().get(i + 1).id()))
                                    || plan.steps().get(i + 1).alternative()
                                    || (matched.get(i).contains(identity) != plan.steps().get(i + 1).excluded()
                                        && !(plan.steps().get(i + 1).excluded()
                                            && unknown.getOrDefault(plan.steps().get(i + 1).domain(), Set.of()).contains(identity))))
                            && (either.isEmpty() || either.stream().anyMatch(s -> s.contains(identity)));
            if (!keep) continue;
            var row = new LinkedHashMap<String, Object>();
            for (var field : workflow2.outputFields()) {
                if (field.from().equals("identity")) { row.put(field.name(), identity); continue; }
                var source = field.from().substring(0, field.from().lastIndexOf('.'));
                // With "or", a row need not match every step; a field from a step it did not match is left out.
                if (ran.contains(source) && values.get(identity).containsKey(field.from()))
                    row.put(field.name(), values.get(identity).get(field.from()));
            }
            // Every subject is listed; one the step did not return has none.
            var each = plan.summary();
            if (each != null && each.op().equals("perSubject")) {
                var step = plan.steps().stream().filter(s -> s.id().equals(each.stepId())).findFirst().orElseThrow();
                var prefix = step.domain() + "." + step.capability() + ".";
                var found = values.get(identity).get(prefix + each.measure());
                // A returned row without the count means the caller may not read it; "0" would be false.
                if (found == null && values.get(identity).keySet().stream().anyMatch(k -> k.startsWith(prefix)))
                    return new Outcome("DENIED", "The caller cannot read '" + each.measure() + "'.", plan, List.of(), List.copyOf(diagnostics));
                // Unknown to the domain is not zero: the count is left out and coverage names the subject.
                if (!unknown.getOrDefault(step.domain(), Set.of()).contains(identity)) row.put(each.field(), found == null ? "0" : found);
            }
            rows.add(row);
        }
        var subjects = universe;
        var coverage = plan.steps().stream().skip(1).map(Planner.Step::domain).filter(d -> !d.equals(plan.steps().get(0).domain()))
                .distinct().sorted().map(d -> {
                    var missing = unknown.get(d);
                    return missing == null ? new DomainRecognition(d, subjects.size(), null, List.of())
                            : new DomainRecognition(d, subjects.size(), subjects.size() - missing.size(), missing.stream().sorted().toList());
                }).toList();
        var gaps = coverage.stream().flatMap(c -> c.unrecognised().stream()).distinct().count();
        var message = rows.size() + " " + workflow.outputEntity() + " row(s)."
                + (gaps == 0 ? "" : " " + gaps + " subject(s) are unknown to at least one domain; see coverage.");
        return new Outcome("COMPLETED", message, plan, List.copyOf(rows), List.copyOf(diagnostics), null, coverage);
    }

    // Reads every page of a listing, then returns the one number asked for.
    private Outcome summarize(Planner.Result plan, String bearerToken, String asOf, List<String> diagnostics) {
        var summary = plan.summary();
        var step = plan.steps().get(0);
        var count = 0;
        var values = new ArrayList<java.math.BigDecimal>();
        String after = null;
        try {
            while (true) {
                var response = endpoints.get(step.domain()).executePage(step.capability(), asOf, bearerToken, after, MAXIMUM_PAGE_SIZE);
                if (!response.domain().equals(step.domain()) || !response.capability().equals(step.capability())
                        || !response.fingerprint().equalsIgnoreCase(step.metadataFingerprint()))
                    throw new IllegalStateException(step.domain() + " answered with a domain, capability or metadata fingerprint different from the plan pinned");
                if (response.rows().isEmpty()) break;
                var last = response.rows().stream().map(r -> r.identity()).max(String::compareTo).orElseThrow();
                if (after != null && last.compareTo(after) <= 0) throw new IllegalStateException(step.domain() + " did not advance the page");
                after = last;
                for (var row : response.rows()) {
                    count++;
                    if (summary.measure() == null) continue;
                    if (!row.values().containsKey(summary.measure()))
                        throw new DomainAccessDeniedException("The caller cannot read '" + summary.measure() + "'.");
                    var value = row.values().get(summary.measure());
                    if (value != null) values.add(new java.math.BigDecimal(value.toString()));
                }
            }
        } catch (DomainAccessDeniedException e) {
            return new Outcome("DENIED", e.getMessage(), plan, List.of(), List.copyOf(diagnostics));
        }
        // An average of nothing has no value, so the field is left out.
        var row = new LinkedHashMap<String, Object>();
        if (summary.op().equals("count")) row.put(summary.field(), Integer.toString(count));
        else if (!values.isEmpty())
            row.put(summary.field(), values.stream().reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
                    .divide(java.math.BigDecimal.valueOf(values.size()), 2, java.math.RoundingMode.HALF_UP).toPlainString());
        return new Outcome("COMPLETED", "1 summary row.", plan, List.of(row), List.copyOf(diagnostics));
    }

    // A cursor is only a position: the domain checks the caller's claims and tenant again on every page.
    private static String listing(Planner.Result plan, String asOf) {
        return plan.steps().get(0).domain() + "." + plan.steps().get(0).capability() + "|" + plan.intentFingerprint() + "|" + asOf;
    }

    private static String position(String listing, String cursor) {
        if (cursor == null) return null;
        var parts = new String(java.util.Base64.getUrlDecoder().decode(cursor), java.nio.charset.StandardCharsets.UTF_8).split("\n", 2);
        if (parts.length != 2 || !parts[0].equals(listing))
            throw new IllegalArgumentException("The cursor does not belong to this listing.");
        return parts[1];
    }

    // A number the caller may not read is not silently treated as a match or a miss.
    private static java.math.BigDecimal number(java.util.Map<String, Object> values, String measure) {
        var found = values.get(measure);
        if (found == null) throw new DomainAccessDeniedException("The caller cannot read '" + measure + "'.");
        return new java.math.BigDecimal(found.toString());
    }

    private static boolean meets(java.util.Map<String, Object> values, Planner.ThresholdCondition condition) {
        if (condition.op().equals("missing") || condition.op().equals("present")) {
            if (!values.containsKey(condition.measure()))
                throw new DomainAccessDeniedException("The caller cannot read '" + condition.measure() + "'.");
            var name = values.get(condition.measure());
            return (name == null || name.toString().isBlank()) == condition.op().equals("missing");
        }
        var actual = number(values, condition.measure());
        // "average > n" is compared as "sum > n * count", which needs no rounding.
        var limit = condition.per() == null ? condition.number() : condition.number().multiply(number(values, condition.per()));
        var order = actual.compareTo(limit);
        return switch (condition.op()) { case "eq" -> order == 0; case "gte" -> order >= 0; default -> order > 0; };
    }
}
