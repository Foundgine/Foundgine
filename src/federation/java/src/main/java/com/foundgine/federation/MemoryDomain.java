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

    public record Row(String identity, Map<String, Object> values) {}
    public record Response(String domain, String capability, String fingerprint, List<Row> rows) {}

    public static final class DeniedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public DeniedException(String message) { super(message); }
    }

    public Response execute(String capabilityName, List<String> identities, String asOf, Set<String> callerClaims) {
        var capability = domain.capability(capabilityName);
        if (capability == null) throw new IllegalArgumentException("Unknown capability " + domain.name() + "." + capabilityName);
        if (callerClaims == null || !callerClaims.containsAll(capability.requiredClaims()))
            throw new DeniedException("Caller lacks the claims required by " + domain.name() + "." + capabilityName + ".");
        if (asOf == null || !asOf.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException("asOf must be an ISO date");
        var model = domain.model(capability.model());
        var filter = identities == null ? null : Set.copyOf(identities);
        var groups = new TreeMap<String, List<Map<String, String>>>();
        for (var row : domain.data().getOrDefault(model.name(), List.of())) {
            if (!capability.where().stream().allMatch(p -> matches(p, row.get(p.property()), asOf))) continue;
            var identity = identity(model, row, capability.identity());
            if (identity == null || (filter != null && !filter.contains(identity))) continue;
            groups.computeIfAbsent(identity, k -> new ArrayList<>()).add(row);
        }
        var rows = new ArrayList<Row>();
        for (var e : groups.entrySet()) {
            var values = new LinkedHashMap<String, Object>();
            for (var m : capability.measures()) values.put(m.name(), measure(m, e.getValue()));
            rows.add(new Row(e.getKey(), values));
        }
        return new Response(domain.name(), capability.name(), domain.fingerprint(), List.copyOf(rows));
    }

    private String identity(Definitions.Model model, Map<String, String> row, String path) {
        var parts = path.split("\\.");
        if (parts.length == 1) return row.get(parts[0]);
        var rel = model.relationship(parts[0]);
        var key = row.get(rel.sourceProperty());
        for (var target : domain.data().getOrDefault(rel.target(), List.of()))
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
