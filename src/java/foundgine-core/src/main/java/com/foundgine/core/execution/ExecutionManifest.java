package com.foundgine.core.execution;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.query.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * The authority of one operation, derived only from the authorized Execution IR and independent of
 * any provider technology. Paging and ordering direction are not authority and are left out; the
 * Execution IR covers them. The fingerprint is the same in C# and Java. It is a consistency digest,
 * not a signature.
 */
public final class ExecutionManifest {
    /**
     * A field read by a filter or ordering, reached from a node through {@code path}. A null field
     * means the related rows themselves are read, as by a count.
     */
    public record Read(List<RelationshipId> path, FieldId field) {
        public Read {
            path = List.copyOf(path);
        }
    }

    /** What one execution node may return, read and traverse, and under which rules. */
    public record Node(
            int id,
            Integer parentId,
            ExecutionOperation operation,
            EntityId entityId,
            RelationshipId viaRelationship,
            ConnectionId viaConnection,
            List<FieldId> fields,
            AuthorizationPredicate rowRule,
            SemanticFilterExpression filter,
            List<Read> reads,
            List<RelatedRowAuthorization> relatedRules,
            List<SemanticOrderTerm> order,
            Integer limit,
            Integer offset,
            boolean continuation) {}

    private final List<Node> nodes;
    private final List<String> requiredSecurityInvariants;
    private final String contractFingerprint;
    private final String authorizationFingerprint;
    private final String fingerprint;

    private ExecutionManifest(
            List<Node> nodes, List<String> invariants, String contract, String authorization) {
        this.nodes = List.copyOf(nodes);
        this.requiredSecurityInvariants = List.copyOf(invariants);
        this.contractFingerprint = contract;
        this.authorizationFingerprint = authorization;
        this.fingerprint = computeFingerprint();
    }

    public List<Node> nodes() {
        return nodes;
    }

    public List<String> requiredSecurityInvariants() {
        return requiredSecurityInvariants;
    }

    public String contractFingerprint() {
        return contractFingerprint;
    }

    public String authorizationFingerprint() {
        return authorizationFingerprint;
    }

    public String fingerprint() {
        return fingerprint;
    }

    /** Refuses an IR that traverses a relationship without a recorded rule or holds anything unknown. */
    public static ExecutionManifest from(ExecutionIR ir) {
        Objects.requireNonNull(ir, "ir");
        var nodes = new ArrayList<Node>();
        add(ir.root(), null, nodes);
        return new ExecutionManifest(
                nodes,
                ir.requiredSecurityInvariants().stream().distinct().sorted().toList(),
                ir.authorizationBinding().contractFingerprint(),
                ir.authorizationBinding().authorizationFingerprint());
    }

    private static void add(ExecutionIRNode node, Integer parent, List<Node> nodes) {
        if (nodes.stream().anyMatch(x -> x.id() == node.id()))
            throw new IllegalStateException("Execution node id " + node.id() + " is used twice.");

        var reads = new TreeMap<String, Read>();
        var options = node.queryOptions();
        var filter = options == null ? null : options.filter();
        if (filter != null) collect(filter, List.of(), reads);
        if (options != null)
            for (var term : options.order())
                // Ordering by a count reads rows, not the named field.
                read(
                        reads,
                        term.path(),
                        term.aggregate() == SemanticOrderAggregate.COUNT ? null : term.field());

        var rules = new ArrayList<RelatedRowAuthorization>();
        if (options != null && options.relatedAuthorization() != null)
            rules.addAll(options.relatedAuthorization());
        rules.sort(Comparator.comparingLong(x -> x.relationship().value()));
        for (var read : reads.values())
            for (var hop : read.path())
                if (rules.stream().noneMatch(x -> x.relationship().equals(hop)))
                    throw new IllegalStateException(
                            "Relationship '"
                                    + hop.value()
                                    + "' is read without a recorded authorization rule.");

        nodes.add(
                new Node(
                        node.id(),
                        parent,
                        node.operation(),
                        node.entityId(),
                        node.viaRelationship(),
                        node.viaConnection(),
                        node.fields().stream()
                                .distinct()
                                .sorted(Comparator.comparingLong(FieldId::value))
                                .toList(),
                        node.authorization(),
                        filter,
                        List.copyOf(reads.values()),
                        List.copyOf(rules),
                        options == null ? List.of() : options.order(),
                        options == null ? null : options.limit(),
                        options == null ? null : options.offset(),
                        options != null && options.after() != null));
        for (var child : node.children()) add(child, node.id(), nodes);
    }

    private static void collect(
            SemanticFilterExpression filter, List<RelationshipId> path, Map<String, Read> reads) {
        if (filter instanceof SemanticFieldFilter field) {
            read(reads, path, field.field());
        } else if (filter instanceof SemanticAndFilter and) {
            and.expressions().forEach(x -> collect(x, path, reads));
        } else if (filter instanceof SemanticOrFilter or) {
            or.expressions().forEach(x -> collect(x, path, reads));
        } else if (filter instanceof SemanticRelationshipFilter related) {
            var next = append(path, related.relationship());
            read(reads, next, null);
            collect(related.predicate(), next, reads);
        } else if (filter instanceof SemanticAggregateFilter aggregate) {
            var next = append(path, aggregate.relationship());
            read(reads, next, aggregate.field());
            if (aggregate.predicate() != null) collect(aggregate.predicate(), next, reads);
        } else {
            throw new UnsupportedOperationException(
                    "Unknown filter '" + filter.getClass().getSimpleName() + "'.");
        }
    }

    private static List<RelationshipId> append(List<RelationshipId> path, RelationshipId hop) {
        var next = new ArrayList<>(path);
        next.add(hop);
        return next;
    }

    private static void read(Map<String, Read> reads, List<RelationshipId> path, FieldId field) {
        var key = new StringJoiner(".");
        path.forEach(x -> key.add(Long.toString(x.value())));
        reads.put(
                key + ":" + (field == null ? "-" : Long.toString(field.value())),
                new Read(path, field));
    }

    // Canonical text, mirrored line for line in ExecutionManifest.cs. Enums are written as ordinals.
    private String computeFingerprint() {
        var b = new StringBuilder("foundgine-execution-manifest-v2");
        text(b, contractFingerprint);
        text(b, authorizationFingerprint);
        requiredSecurityInvariants.forEach(x -> text(b, x));
        for (var n : nodes) {
            b.append("|node:")
                    .append(n.id())
                    .append(',')
                    .append(n.parentId() == null ? "-" : n.parentId().toString())
                    .append(',')
                    .append(n.operation().ordinal())
                    .append(',')
                    .append(n.entityId().value())
                    .append(',');
            if (n.viaRelationship() == null) b.append('-');
            else b.append(n.viaRelationship().value());
            b.append(',');
            if (n.viaConnection() == null) b.append('-');
            else b.append(n.viaConnection().value());
            b.append("|fields:");
            n.fields().forEach(f -> b.append(f.value()).append(','));
            b.append("|rule:");
            predicate(b, n.rowRule());
            b.append("|filter:");
            filter(b, n.filter());
            b.append("|reads:");
            for (var read : n.reads()) {
                read.path().forEach(hop -> b.append(hop.value()).append('.'));
                b.append(':');
                if (read.field() == null) b.append('-');
                else b.append(read.field().value());
                b.append(',');
            }
            b.append("|order:");
            for (var term : n.order()) {
                if (term.path() != null) term.path().forEach(hop -> b.append(hop.value()).append('.'));
                b.append(':').append(term.field().value()).append(':').append(term.direction().ordinal())
                        .append(':').append(term.aggregate().ordinal()).append(',');
            }
            b.append("|page:").append(n.limit() == null ? "-" : n.limit().toString()).append(',')
                    .append(n.offset() == null ? "-" : n.offset().toString()).append(',')
                    .append(n.continuation() ? '1' : '0');
            b.append("|related:");
            for (var related : n.relatedRules()) {
                b.append(related.relationship().value()).append('=');
                predicate(b, related.predicate());
                b.append(',');
            }
        }
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(b.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }

    static void text(StringBuilder b, String value) {
        if (value == null) b.append("|-");
        else b.append('|').append(value.length()).append(':').append(value);
    }

    static void predicate(StringBuilder b, AuthorizationPredicate p) {
        if (p == null) {
            b.append('-');
            return;
        }
        b.append(p.kind().ordinal()).append('(');
        text(b, p.name());
        text(b, p.value());
        predicate(b, p.left());
        b.append(',');
        predicate(b, p.right());
        b.append(')');
    }

    static void filter(StringBuilder b, SemanticFilterExpression filter) {
        if (filter == null) {
            b.append('-');
        } else if (filter instanceof SemanticFieldFilter f) {
            b.append("f(").append(f.field().value()).append(',').append(f.operator().ordinal());
            value(b, f.value());
            b.append(')');
        } else if (filter instanceof SemanticRelationshipFilter r) {
            b.append("r(")
                    .append(r.relationship().value())
                    .append(',')
                    .append(r.quantifier().ordinal())
                    .append(',');
            filter(b, r.predicate());
            b.append(')');
        } else if (filter instanceof SemanticAggregateFilter a) {
            b.append("g(")
                    .append(a.relationship().value())
                    .append(',')
                    .append(a.aggregate().ordinal())
                    .append(',');
            if (a.field() == null) b.append('-');
            else b.append(a.field().value());
            b.append(',').append(a.operator().ordinal());
            value(b, a.value());
            filter(b, a.predicate());
            b.append(')');
        } else if (filter instanceof SemanticAndFilter and) {
            b.append("and(");
            and.expressions().forEach(x -> filter(b, x));
            b.append(')');
        } else if (filter instanceof SemanticOrFilter or) {
            b.append("or(");
            or.expressions().forEach(x -> filter(b, x));
            b.append(')');
        } else {
            throw new UnsupportedOperationException(
                    "Unknown filter '" + filter.getClass().getSimpleName() + "'.");
        }
    }

    /** The canonical form of one value, shared with the access verifier. */
    static String encodeValue(Object value) {
        var b = new StringBuilder();
        value(b, value);
        return b.toString();
    }

    // Values use explicit cross-language encodings; unsupported runtime-specific types are refused.
    private static void value(StringBuilder b, Object value) {
        if (value == null) {
            b.append("|-");
        } else if (value instanceof Boolean x) {
            b.append(x ? "|b:1" : "|b:0");
        } else if (value instanceof Integer
                || value instanceof Long
                || value instanceof Short
                || value instanceof Byte) {
            b.append("|i:").append(value);
        } else if (value instanceof BigDecimal d) {
            b.append("|d:")
                    .append(d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString());
        } else if (value instanceof Float f) {
            // Encode IEEE-754 bits so Java and .NET produce identical canonical text.
            b.append("|f32:").append(String.format(java.util.Locale.ROOT, "%08x", Float.floatToIntBits(f)));
        } else if (value instanceof Double d) {
            // Bit representation preserves signed zero and avoids runtime-specific decimal formatting.
            b.append("|f64:").append(String.format(java.util.Locale.ROOT, "%016x", Double.doubleToLongBits(d)));
        } else if (value instanceof String s) {
            b.append("|s");
            text(b, s);
        } else if (value instanceof UUID u) {
            b.append("|u:").append(u);
        } else if (value instanceof Iterable<?> list) {
            b.append("|[");
            list.forEach(x -> value(b, x));
            b.append(']');
        } else {
            throw new UnsupportedOperationException(
                    "Cannot fingerprint a value of type '" + value.getClass().getSimpleName() + "'.");
        }
    }
}
