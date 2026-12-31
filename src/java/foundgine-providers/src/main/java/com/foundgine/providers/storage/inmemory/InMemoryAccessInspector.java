package com.foundgine.providers.storage.inmemory;

import static com.foundgine.core.execution.AccessConformance.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.MutationConformance.Assignment;
import com.foundgine.core.execution.MutationConformance.Step;
import com.foundgine.core.execution.mutation.ExecutionMutationIR;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Says what the in-memory engine will do with an {@link InMemoryPlan} or a mutation batch. It reports the engine's
 * behavior, not the plan's intent: a filter the engine ignores is not reported. Data is addressed by ids, so a
 * storage binding names objects and columns with {@link #objectName} and {@link #columnName}.
 */
public final class InMemoryAccessInspector implements MutationConformance.WriteInspector {
    private final IMetadataProvider metadata;

    public InMemoryAccessInspector(IMetadataProvider metadata) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
    }

    @Override
    public String dialect() {
        return "in-memory";
    }

    public static String objectName(EntityId id) {
        return "entity:" + Long.toUnsignedString(id.value());
    }

    public static String columnName(FieldId id) {
        return "field:" + Long.toUnsignedString(id.value());
    }

    @Override
    public AccessConformance.Inspection inspect(Object artifact) {
        if (!(artifact instanceof InMemoryPlan plan))
            return AccessConformance.Inspection.unprovable("in-memory.artifact");
        var scopes = new ArrayList<Scope>();
        var outputs = new ArrayList<Output>();
        var reason = visit(plan.ir().root(), null, scopes, outputs);
        if (reason != null) return AccessConformance.Inspection.unprovable(reason);
        return new AccessConformance.Inspection(
                new Description("read", scopes.stream().map(Scope::object).distinct().toList(), List.of(),
                        scopes, outputs,
                        page(plan.ir().root().queryOptions() == null ? null : plan.ir().root().queryOptions().limit()),
                        page(plan.ir().root().queryOptions() == null ? null : plan.ir().root().queryOptions().offset())),
                null);
    }

    private static AccessConformance.Operand page(Integer value) {
        return value == null ? null : new AccessConformance.Operand("value", 0, AccessConformance.encodeValue(value));
    }

    private String visit(ExecutionIRNode node, ExecutionIRNode parent, List<Scope> scopes, List<Output> outputs) {
        if (scopes.size() >= 64) return "in-memory.too-large";
        var join = Join.ROOT;
        String parentColumn = null;
        String childColumn = null;
        if (parent != null) {
            if (node.viaRelationship() == null || node.viaConnection() != null) return "in-memory.traversal";
            var relationship = metadata.getRelationship(node.viaRelationship());
            if (!relationship.source().equals(parent.entityId()) || !relationship.target().equals(node.entityId()))
                return "in-memory.traversal";
            // The engine combines parent and child rows, so a parent without a child row is dropped.
            join = Join.INNER;
            parentColumn = columnName(field(relationship.source(), relationship.sourceKey().columnId()));
            childColumn = columnName(field(relationship.target(), relationship.targetKey().columnId()));
        }

        var parts = new ArrayList<Predicate>();
        var ordered = new ArrayList<com.foundgine.core.execution.AccessConformance.Order>();
        if (node.authorization() != null) {
            var rule = rule(node.authorization(), node.id(), node.entityId(), 0);
            if (rule == null) return "in-memory.row-rule";
            parts.add(rule);
        }
        // Only the root's query options are applied by the engine.
        var options = node.queryOptions();
        if (parent == null && options != null) {
            if (options.filter() != null) {
                var filter = filter(options.filter(), node.id(), 0);
                if (filter == null) return "in-memory.filter";
                parts.add(filter);
            }
            // The engine sorts by root fields and does not apply a cursor.
            if (options.after() != null) return "in-memory.cursor";
            options.effectiveOrder().stream().filter(x -> x.isRootField())
                    .forEach(x -> ordered.add(new com.foundgine.core.execution.AccessConformance.Order(
                            columnName(x.field()),
                            x.direction() == com.foundgine.core.semantic.query.SemanticSortDirection.DESC)));
        }

        scopes.add(new Scope(node.id(), parent == null ? null : parent.id(), objectName(node.entityId()), join,
                parentColumn, childColumn, and(parts), ordered));
        for (var f : node.fields())
            outputs.add(new Output(node.id() + ":" + columnName(f), node.id(), columnName(f)));
        for (var child : node.children()) {
            var reason = visit(child, node, scopes, outputs);
            if (reason != null) return reason;
        }
        return null;
    }

    @Override
    public MutationConformance.Inspection inspectWrite(Object artifact) {
        if (!(artifact instanceof ExecutionMutationIR ir) || ir.operations().size() > 64)
            return unproven("in-memory.artifact");
        var steps = new ArrayList<Step>();
        for (int i = 0; i < ir.operations().size(); i++) {
            var op = ir.operations().get(i);
            var entity = metadata.getEntity(op.entity().id());

            var assignments = new ArrayList<Assignment>();
            for (var field : op.fields()) {
                Operand value;
                var source = field.source();
                if (source != null) {
                    if (source.sourceOperationIndex() < 0 || source.sourceOperationIndex() >= i)
                        return unproven("in-memory.result-reference");
                    value = new Operand("result", source.sourceOperationIndex(), columnName(source.sourceField()));
                } else {
                    value = new Operand("value", 0, encodeValue(field.value()));
                }
                assignments.add(new Assignment(columnName(field(op.entity().id(), field.column())), value));
            }

            var conflicts = new ArrayList<String>();
            if (op.kind() == MutationKind.UPSERT) {
                var columns = op.conflictColumns() != null ? op.conflictColumns()
                        : entity.primaryKey() == null ? List.<ColumnId>of()
                        : List.of(entity.primaryKey().columnId());
                columns.forEach(x -> conflicts.add(columnName(field(op.entity().id(), x))));
            }
            var onConflict = op.kind() == MutationKind.UPSERT
                    ? assignments.stream().filter(x -> !conflicts.contains(x.column())).toList()
                    : List.<Assignment>of();

            // Mirrors the engine: creates are unconditional, and an upsert applies its target rule but no filter.
            var parts = new ArrayList<Predicate>();
            var target = op.rowRules() == null ? null : op.rowRules().target();
            if (target != null && op.kind() != MutationKind.CREATE) {
                var rule = rule(target, i, op.entity().id(), 0);
                if (rule == null) return unproven("in-memory.row-rule");
                parts.add(rule);
            }
            if (op.kind() == MutationKind.UPDATE || op.kind() == MutationKind.DELETE) {
                var filter = op.filter() == null ? null : filter(op.filter(), i, 0);
                if (filter == null) return unproven("in-memory.filter");
                parts.add(filter);
            }

            Predicate newValues = null;
            var values = op.rowRules() == null ? null : op.rowRules().values();
            if (values != null) {
                // An update checks only the parts that read an assigned column. Every other part must already
                // limit the changed rows.
                if (op.kind() == MutationKind.UPDATE) {
                    var assigned = new HashSet<String>();
                    for (var f : entity.effectiveFields())
                        if (f.column() != null && op.fields().stream()
                                .anyMatch(x -> x.column().equals(f.column().columnId())))
                            assigned.add(f.name());
                    var held = new HashSet<AuthorizationPredicate>();
                    conjuncts(target, held);
                    var checked = new ArrayList<AuthorizationPredicate>();
                    conjuncts(values, checked);
                    if (checked.stream().anyMatch(x -> !reads(x, assigned) && !held.contains(x)))
                        return unproven("in-memory.new-value-rule-skipped");
                }
                newValues = rule(values, i, op.entity().id(), 0);
                if (newValues == null) return unproven("in-memory.row-rule");
            }

            var returning = op.returnFields() == null ? List.<String>of()
                    : op.returnFields().stream().map(InMemoryAccessInspector::columnName).toList();
            steps.add(new Step(op.kind().name().toLowerCase(Locale.ROOT), objectName(op.entity().id()), assignments,
                    onConflict, and(parts), newValues, conflicts, returning));
        }
        // A batch is published only when every operation succeeded.
        return new MutationConformance.Inspection(
                new MutationConformance.Description(
                        true, steps.stream().map(Step::object).distinct().toList(), List.of(), steps),
                null);
    }

    @Override
    public ArtifactDigest digest(Object artifact) {
        var text = new Canonical();
        if (artifact instanceof InMemoryPlan plan) {
            text.add("read").add(plan.ir().authorizationBinding().contractFingerprint())
                    .add(plan.ir().authorizationBinding().authorizationFingerprint());
            text.node(plan.ir().root(), 0);
        } else if (artifact instanceof ExecutionMutationIR ir) {
            text.add("write");
            ir.operations().forEach(text::operation);
            for (var d : ir.dependencies())
                text.add(d.sourceOperationIndex()).add(d.targetOperationIndex()).add(d.sourceField().value())
                        .add(d.targetColumn().value());
        } else {
            throw new IllegalArgumentException("Not an in-memory artifact.");
        }
        return new ArtifactDigest(hash(text.structure), hash(text.parameters));
    }

    private static String hash(StringBuilder b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(b.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MutationConformance.Inspection unproven(String reason) {
        return new MutationConformance.Inspection(null, reason);
    }

    private FieldId field(EntityId entity, ColumnId column) {
        return metadata.getEntity(entity).effectiveFields().stream()
                .filter(x -> x.column() != null && x.column().columnId().equals(column))
                .findFirst().orElseThrow().id();
    }

    private static Predicate and(List<Predicate> parts) {
        if (parts.isEmpty()) return null;
        return parts.size() == 1 ? parts.get(0) : new Predicate("and", parts, null, null);
    }

    private Predicate rule(AuthorizationPredicate p, int node, EntityId entity, int depth) {
        if (depth > 32) return null;
        switch (p.kind()) {
            case AND, OR -> {
                var left = p.left() == null ? null : rule(p.left(), node, entity, depth + 1);
                var right = p.right() == null ? null : rule(p.right(), node, entity, depth + 1);
                return left == null || right == null ? null
                        : new Predicate(p.kind() == AuthorizationPredicateKind.AND ? "and" : "or",
                                List.of(left, right), null, null);
            }
            case NOT -> {
                var inner = p.left() == null ? null : rule(p.left(), node, entity, depth + 1);
                return inner == null ? null : new Predicate("not", List.of(inner), null, null);
            }
            case EQUAL, NOT_EQUAL -> {
                var a = operand(p.left(), node, entity);
                var b = operand(p.right(), node, entity);
                return a == null || b == null ? null
                        : new Predicate(p.kind() == AuthorizationPredicateKind.EQUAL ? "eq" : "neq",
                                List.of(), a, b);
            }
            default -> {
                return null;
            }
        }
    }

    private Operand operand(AuthorizationPredicate p, int node, EntityId entity) {
        if (p == null) return null;
        if (p.kind() == AuthorizationPredicateKind.CONSTANT) return new Operand("value", 0, encodeValue(p.value()));
        if (p.kind() != AuthorizationPredicateKind.MEMBER_ACCESS || p.left() == null) return null;
        if (p.left().kind() == AuthorizationPredicateKind.CONTEXT_PARAMETER)
            return new Operand("context", 0, p.left().name() + "." + p.name());
        if (p.left().kind() != AuthorizationPredicateKind.RESOURCE_PARAMETER) return null;
        return metadata.getEntity(entity).effectiveFields().stream()
                .filter(x -> x.name().equals(p.name())).findFirst()
                .map(x -> new Operand("column", node, columnName(x.id()))).orElse(null);
    }

    private static Predicate filter(SemanticFilterExpression filter, int node, int depth) {
        if (depth > 32) return null;
        if (filter instanceof SemanticFieldFilter f)
            return new Predicate(f.operator().name().toLowerCase(Locale.ROOT), List.of(),
                    new Operand("column", node, columnName(f.field())),
                    new Operand("value", 0, encodeValue(f.value())));
        if (filter instanceof SemanticAndFilter and) return group("and", and.expressions(), node, depth);
        if (filter instanceof SemanticOrFilter or) return group("or", or.expressions(), node, depth);
        return null;
    }

    private static Predicate group(String kind, List<SemanticFilterExpression> filters, int node, int depth) {
        var parts = new ArrayList<Predicate>();
        for (var x : filters) {
            var part = filter(x, node, depth + 1);
            if (part == null) return null;
            parts.add(part);
        }
        return new Predicate(kind, parts, null, null);
    }

    private static void conjuncts(AuthorizationPredicate p, Collection<AuthorizationPredicate> into) {
        if (p == null) return;
        if (p.kind() == AuthorizationPredicateKind.AND) {
            conjuncts(p.left(), into);
            conjuncts(p.right(), into);
        } else {
            into.add(p);
        }
    }

    private static boolean reads(AuthorizationPredicate p, Set<String> names) {
        if (p == null) return false;
        if (p.kind() == AuthorizationPredicateKind.MEMBER_ACCESS && p.left() != null
                && p.left().kind() == AuthorizationPredicateKind.RESOURCE_PARAMETER)
            return names.contains(p.name());
        return reads(p.left(), names) || reads(p.right(), names);
    }

    // Everything the engine reads, length-prefixed. Values go into their own digest as well.
    private static final class Canonical {
        private final StringBuilder structure = new StringBuilder();
        private final StringBuilder parameters = new StringBuilder();

        Canonical add(Object value) {
            if (value == null) {
                structure.append("-;");
            } else {
                var s = value.toString();
                structure.append(s.length()).append(':').append(s);
            }
            return this;
        }

        private void value(Object value) {
            var s = encodeValue(value);
            add(s);
            parameters.append(s.length()).append(':').append(s);
        }

        void node(ExecutionIRNode n, int depth) {
            if (depth > 32) throw new IllegalStateException("The plan is too deep.");
            add("node").add(n.id()).add(n.entityId().value())
                    .add(n.viaRelationship() == null ? null : n.viaRelationship().value())
                    .add(n.viaConnection() == null ? null : n.viaConnection().value());
            n.fields().forEach(f -> add(f.value()));
            rule(n.authorization(), 0);
            var o = n.queryOptions();
            if (o != null) {
                add("options").add(o.after());
                filter(o.filter(), 0);
                for (var t : o.effectiveOrder()) add("order").add(t);
                value(o.limit());
                value(o.offset());
            }
            n.children().forEach(child -> node(child, depth + 1));
            add("end");
        }

        void operation(MutationOperation op) {
            add("op").add(op.kind()).add(op.entity().id().value());
            for (var f : op.fields()) {
                var source = f.source();
                add(f.column().value())
                        .add(source == null ? null : source.sourceOperationIndex())
                        .add(source == null ? null : source.sourceField().value());
                value(f.value());
            }
            add("conflict").add(op.conflictColumns() == null);
            if (op.conflictColumns() != null) op.conflictColumns().forEach(c -> add(c.value()));
            add("return");
            if (op.returnFields() != null) op.returnFields().forEach(f -> add(f.value()));
            filter(op.filter(), 0);
            var rules = op.rowRules();
            rule(rules == null ? null : rules.target(), 0);
            rule(rules == null ? null : rules.values(), 0);
            if (rules != null)
                for (var r : rules.related()) {
                    add("related").add(r.relationship().value());
                    rule(r.predicate(), 0);
                }
        }

        private void rule(AuthorizationPredicate p, int depth) {
            if (p == null) {
                add(null);
                return;
            }
            if (depth > 32) throw new IllegalStateException("The row rule is too deep.");
            add(p.kind()).add(p.name());
            value(p.value());
            rule(p.left(), depth + 1);
            rule(p.right(), depth + 1);
        }

        private void filter(SemanticFilterExpression filter, int depth) {
            if (depth > 32) throw new IllegalStateException("The filter is too deep.");
            if (filter == null) {
                add(null);
            } else if (filter instanceof SemanticFieldFilter f) {
                add("field").add(f.field().value()).add(f.operator());
                value(f.value());
            } else if (filter instanceof SemanticAndFilter and) {
                add("and").add(and.expressions().size());
                and.expressions().forEach(x -> filter(x, depth + 1));
            } else if (filter instanceof SemanticOrFilter or) {
                add("or").add(or.expressions().size());
                or.expressions().forEach(x -> filter(x, depth + 1));
            } else {
                throw new UnsupportedOperationException("The in-memory engine cannot apply this filter.");
            }
        }
    }
}
