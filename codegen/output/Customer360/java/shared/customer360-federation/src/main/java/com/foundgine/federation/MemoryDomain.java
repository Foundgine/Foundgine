package com.foundgine.federation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * In-memory provider for one domain, driven only by that domain's YAML. It enforces the capability's required
 * claims itself, so a domain stays its own security boundary even when the orchestrator already checked.
 */
public final class MemoryDomain {
    private final Definitions.Domain domain;

    public MemoryDomain(Definitions.Domain domain) { this.domain = domain; }

    public Definitions.Domain definition() { return domain; }

    /** Publishes the exact contract pinned by the federation root; provider data is deliberately excluded. */
    public DomainMetadata metadata() {
        var models = domain.models().stream().map(Definitions.Model::name).sorted().toList();
        var capabilities = new TreeMap<String, List<String>>();
        for (var capability : domain.capabilities())
            capabilities.put(capability.name(), capability.requiredClaims().stream().sorted().toList());
        return new DomainMetadata(domain.name(), domain.version(), domain.fingerprint(), models, Map.copyOf(capabilities));
    }

    public record Row(String identity, Map<String, Object> values) {}
    /** {@code recognised}: the asked identities this domain knows; null when none were asked or it keeps no register. */
    public record Response(String domain, String capability, String fingerprint, List<Row> rows, List<String> recognised) {
        public Response(String domain, String capability, String fingerprint, List<Row> rows) {
            this(domain, capability, fingerprint, rows, null);
        }
    }

    public static final class DeniedException extends DomainAccessDeniedException {
        private static final long serialVersionUID = 1L;
        public DeniedException(String message) { super(message); }
    }

    public Response execute(String capabilityName, List<String> identities, String asOf, CallerClaimsResolver.CallerContext caller) {
        return execute(capabilityName, identities, asOf, caller, null, null);
    }

    /** Rows are ordered by identity; {@code after} and {@code limit} select one page of them. */
    public Response execute(String capabilityName, List<String> identities, String asOf, CallerClaimsResolver.CallerContext caller,
                            String after, Integer limit) {
        return execute(capabilityName, identities, asOf, caller, after, limit, List.of());
    }

    public Response execute(String capabilityName, List<String> identities, String asOf, CallerClaimsResolver.CallerContext caller,
                            String after, Integer limit, List<RecordFilters.FieldFilter> filters) {
        var capability = domain.capability(capabilityName);
        if (capability == null) throw new IllegalArgumentException("Unknown capability " + domain.name() + "." + capabilityName);
        if (caller == null || !caller.claims().containsAll(capability.requiredClaims()))
            throw new DeniedException("Caller lacks the claims required by " + domain.name() + "." + capabilityName + ".");
        // The tenant comes from the verified credential, never from the request; a caller without one reads nothing.
        if (caller.tenant() == null || caller.tenant().isEmpty())
            throw new DeniedException("Caller has no tenant for " + domain.name() + "." + capabilityName + ".");
        var data = domain.dataFor(caller.tenant());
        if (asOf == null || !asOf.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException("asOf must be an ISO date");
        var model = domain.model(capability.model());
        // Filtering on a field reveals it, so a filter needs the same claims as reading the field.
        for (var x : filters) {
            var measure = !capability.kind().equals("records") ? null
                    : capability.measures().stream().filter(m -> m.name().equals(x.field())).findFirst().orElse(null);
            if (measure == null) throw new IllegalArgumentException(domain.name() + "." + capability.name() + " cannot filter on '" + x.field() + "'");
            if (!caller.claims().containsAll(measure.requiredClaims()))
                throw new DeniedException("Caller lacks the claims required to filter on '" + x.field() + "'.");
            RecordFilters.validate(x, domain.model(capability.model()).property(measure.property()).type(), asOf);
        }
        var filter = identities == null ? null : Set.copyOf(identities);
        var groups = new TreeMap<String, List<Map<String, String>>>();
        for (var row : data.getOrDefault(model.name(), List.of())) {
            if (!capability.where().stream().allMatch(p -> matches(p, row.get(p.property()), asOf))) continue;
            if (!filters.stream().allMatch(x -> {
                var property = model.property(capability.measures().stream().filter(m -> m.name().equals(x.field())).findFirst().orElseThrow().property());
                return RecordFilters.matches(x, property.type(), row.get(property.name()), asOf);
            })) continue;
            var identity = identity(model, data, row, capability.identity());
            if (identity == null || (filter != null && !filter.contains(identity))) continue;
            groups.computeIfAbsent(identity, k -> new ArrayList<>()).add(row);
        }
        var rows = new ArrayList<Row>();
        // A selected field narrows the row to it and the ID, so nothing else leaves the domain.
        var selected = filters.stream().filter(x -> x.op().equals("select")).map(RecordFilters.FieldFilter::field).collect(java.util.stream.Collectors.toSet());
        var fields = capability.measures().stream().filter(m -> caller.claims().containsAll(m.requiredClaims())
                && (selected.isEmpty() || m.name().equals("Id") || selected.contains(m.name()))).toList();
        for (var e : (after == null ? groups : groups.tailMap(after, false)).entrySet()) {
            if (limit != null && rows.size() >= limit) break;
            var values = new LinkedHashMap<String, Object>();
            for (var m : fields) values.put(m.name(), measure(m, e.getValue()));
            rows.add(new Row(e.getKey(), values));
        }
        List<String> recognised = null;
        if (identities != null && domain.identityRegister() != null) {
            var register = domain.identityRegister().split("\\.");
            var known = data.getOrDefault(register[0], List.of()).stream().map(r -> r.get(register[1]))
                    .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
            recognised = identities.stream().filter(known::contains).distinct().sorted().toList();
        }
        return new Response(domain.name(), capability.name(), domain.fingerprint(), List.copyOf(rows), recognised);
    }

    private static String identity(Definitions.Model model, Map<String, List<Map<String, String>>> data, Map<String, String> row, String path) {
        var parts = path.split("\\.");
        if (parts.length == 1) return row.get(parts[0]);
        var rel = model.relationship(parts[0]);
        var key = row.get(rel.sourceProperty());
        for (var target : data.getOrDefault(rel.target(), List.of()))
            if (key != null && key.equals(target.get(rel.targetProperty()))) return target.get(parts[1]);
        return null;
    }

    private static boolean matches(Definitions.Predicate p, String actual, String asOf) {
        if (actual == null) return false;
        var expected = "$asOf".equals(p.value()) ? asOf : p.value();
        return switch (p.op()) {
            case "eq" -> actual.equals(expected);
            case "ne" -> !actual.equals(expected);
            case "in" -> p.values().contains(actual);
            case "before" -> actual.compareTo(expected) < 0;
            case "after" -> actual.compareTo(expected) > 0;
            default -> throw new IllegalStateException(p.op());
        };
    }

    private static Object measure(Definitions.Measure m, List<Map<String, String>> rows) {
        return switch (m.kind()) {
            case "value" -> rows.get(0).get(m.property());
            case "count" -> Integer.toString(rows.size());
            case "sum" -> rows.stream().map(r -> new BigDecimal(r.get(m.property()))).reduce(BigDecimal.ZERO, BigDecimal::add).toPlainString();
            case "collect" -> List.copyOf(new TreeSet<>(rows.stream().map(r -> r.get(m.property())).toList()));
            default -> throw new IllegalStateException(m.kind());
        };
    }
}
