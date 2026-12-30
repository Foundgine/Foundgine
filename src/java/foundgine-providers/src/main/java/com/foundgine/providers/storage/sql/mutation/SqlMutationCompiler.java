package com.foundgine.providers.storage.sql.mutation;

import com.foundgine.providers.storage.sql.query.RelatedRowFilter;
import com.foundgine.providers.storage.sql.query.SqlAuthorizationWriter;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.mutation.ExecutionMutationIR;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.providers.storage.sql.query.*;

import java.util.*;

public final class SqlMutationCompiler {
    private final IMetadataProvider metadata;

    public SqlMutationCompiler(IMetadataProvider metadata) {
        this.metadata = Objects.requireNonNull(metadata);
    }

    public SqlMutationBatchPlan compile(ExecutionMutationIR ir) {
        Objects.requireNonNull(ir);
        return compile(ir.toMutationBatchPlan());
    }

    public SqlMutationBatchPlan compile(MutationBatchPlan plan) {
        Objects.requireNonNull(plan);
        if (plan.operations().isEmpty())
            throw new IllegalArgumentException(
                    "A mutation batch must contain at least one operation.");
        List<SqlMutationPlan> ops = new ArrayList<>();
        for (var op : plan.operations()) ops.add(compile(new MutationPlan(List.of(op))));
        return new SqlMutationBatchPlan(ops, plan.dependencies());
    }

    public SqlMutationPlan compile(MutationPlan plan) {
        Objects.requireNonNull(plan);
        if (plan.operations().size() != 1)
            throw new UnsupportedOperationException(
                    "A mutation plan must contain exactly one operation.");
        var operation = plan.operations().get(0);
        var compiled = switch (operation.kind()) {
            case UPSERT -> compileUpsert(plan.operations().get(0));
            case CREATE -> compileCreate(plan.operations().get(0));
            case UPDATE -> compileUpdate(plan.operations().get(0));
            case DELETE -> compileDelete(plan.operations().get(0));
        };
        MutationAuthority.require(operation, compiled.enforced());
        return compiled;
    }

    private static SqlMutationPlan sealed(
            SqlMutationPlan plan, MutationOperation op, AuthorizationPredicate target) {
        var checks = plan.newValueChecks();
        return plan.sealedWith(
                new MutationAuthority(
                        op.entity().id(),
                        op.kind(),
                        target,
                        checks.isEmpty() ? null : checks.get(0).rule()));
    }

    private static AuthorizationPredicate targetOf(MutationOperation op) {
        return op.rowRules() == null ? null : op.rowRules().target();
    }

    private SqlMutationPlan compileUpsert(MutationOperation op) {
        var e = metadata.getEntity(op.entity().id());
        List<ColumnId> conflicts =
                op.conflictColumns() != null
                        ? op.conflictColumns()
                        : (e.primaryKey() != null ? List.of(e.primaryKey().columnId()) : List.of());
        if (conflicts.isEmpty())
            throw new IllegalArgumentException(
                    "Upsert '" + e.name() + "' has no conflict identity.");
        var fields = op.fields();
        StringBuilder sb =
                new StringBuilder("INSERT INTO ")
                        .append(table(e.effectiveStorageName()))
                        .append(" (");
        List<String> cols = new ArrayList<>();
        for (var f : fields) cols.add(q(resolveColumn(e, f.column())));
        sb.append(String.join(", ", cols)).append(") VALUES (");
        List<SqlParameterBinding> ps = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append("@p").append(i);
            ps.add(binding(e, fields.get(i), "p" + i));
        }
        sb.append(") ON CONFLICT (");
        List<String> cc = new ArrayList<>();
        for (var c : conflicts) cc.add(q(resolveColumn(e, c)));
        sb.append(String.join(", ", cc)).append(") ");
        var updates = fields.stream().filter(f -> !conflicts.contains(f.column())).toList();
        String fallback = null;
        // DO NOTHING overwrites no row, so its target rule holds without any SQL.
        AuthorizationPredicate enforcedTarget = updates.isEmpty() ? targetOf(op) : null;
        String rowRule = null;
        if (updates.isEmpty()) sb.append("DO NOTHING");
        else {
            sb.append("DO UPDATE SET ");
            for (int i = 0; i < updates.size(); i++) {
                if (i > 0) sb.append(", ");
                var f = updates.get(i);
                sb.append(q(resolveColumn(e, f.column())))
                        .append(" = @p")
                        .append(fields.indexOf(f));
            }
            sb.append(" WHERE ");
            for (int i = 0; i < updates.size(); i++) {
                if (i > 0) sb.append(" OR ");
                String c = resolveColumn(e, updates.get(i).column());
                sb.append(table(e.effectiveStorageName()))
                        .append('.')
                        .append(q(c))
                        .append(" IS DISTINCT FROM EXCLUDED.")
                        .append(q(c));
            }
            // An upsert must not overwrite an existing row the caller may not change.
            rowRule = targetRule(op, e, ps);
            if (rowRule != null) enforcedTarget = targetOf(op);
            if (rowRule != null) {
                sb.insert(sb.lastIndexOf(" WHERE ") + " WHERE ".length(), '(');
                sb.append(") AND (").append(rowRule).append(')');
            }
            boolean canFallback =
                    op.returnFields() != null
                            && !op.returnFields().isEmpty()
                            && conflicts.stream()
                                    .allMatch(
                                            c ->
                                                    fields.stream()
                                                            .anyMatch(f -> f.column().equals(c)));
            if (canFallback) {
                StringBuilder fb = new StringBuilder("SELECT ");
                for (int i = 0; i < op.returnFields().size(); i++) {
                    if (i > 0) fb.append(", ");
                    var f = findField(e, op.returnFields().get(i));
                    var c = resolveColumn(e, f.column().columnId());
                    String rn = "r_" + f.id().value();
                    fb.append(table(e.effectiveStorageName()))
                            .append('.')
                            .append(q(c))
                            .append(" AS ")
                            .append(q(rn));
                }
                fb.append(" FROM ").append(table(e.effectiveStorageName())).append(" WHERE ");
                for (int i = 0; i < conflicts.size(); i++) {
                    if (i > 0) fb.append(" AND ");
                    var c = conflicts.get(i);
                    int fi = firstFieldIndex(fields, c);
                    fb.append(q(resolveColumn(e, c))).append(" IS NOT DISTINCT FROM @p").append(fi);
                }
                // The no-change read must not return a row the caller may not see.
                if (rowRule != null) fb.append(" AND (").append(rowRule).append(')');
                fb.append(" LIMIT 1");
                fallback = fb.toString();
            }
        }
        List<MutationReturnBinding> returns = appendReturning(sb, e, op.returnFields());
        return sealed(
                new SqlMutationPlan(sb.toString(), ps, returns, fallback, NewValueCheck.of(op, e)),
                op,
                enforcedTarget);
    }

    private String restrict(
            String where, MutationOperation op, EntityMetadata e, List<SqlParameterBinding> ps) {
        if (op.rowRules() == null || op.rowRules().target() == null) return where;
        return "(" + where + ") AND ("
                + SqlAuthorizationWriter.write(op.rowRules().target(), e, "t0", ps) + ")";
    }

    private String targetRule(MutationOperation op, EntityMetadata e, List<SqlParameterBinding> ps) {
        if (op.rowRules() == null || op.rowRules().target() == null) return null;
        return SqlAuthorizationWriter.write(op.rowRules().target(), e, "t0", ps)
                .replace("\"t0\".", table(e.effectiveStorageName()) + ".");
    }

    private SqlMutationPlan compileCreate(MutationOperation op) {
        var e = metadata.getEntity(op.entity().id());
        var fs = op.fields();
        StringBuilder sb =
                new StringBuilder("INSERT INTO ")
                        .append(table(e.effectiveStorageName()))
                        .append(" (");
        List<String> cs = new ArrayList<>();
        for (var f : fs) cs.add(q(resolveColumn(e, f.column())));
        sb.append(String.join(", ", cs)).append(") VALUES (");
        List<SqlParameterBinding> ps = new ArrayList<>();
        for (int i = 0; i < fs.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append("@p").append(i);
            ps.add(binding(e, fs.get(i), "p" + i));
        }
        sb.append(')');
        return sealed(
                new SqlMutationPlan(
                sb.toString() + returningSql(e, op.returnFields()),
                ps,
                returnBindings(e, op.returnFields()),
                null,
                NewValueCheck.of(op, e)),
                op,
                null);
    }

    private SqlMutationPlan compileUpdate(MutationOperation op) {
        if (op.filter() == null) throw new IllegalArgumentException("Update requires a filter.");
        var e = metadata.getEntity(op.entity().id());
        StringBuilder sb =
                new StringBuilder("UPDATE ")
                        .append(table(e.effectiveStorageName()))
                        .append(" SET ");
        List<SqlParameterBinding> ps = new ArrayList<>();
        for (int i = 0; i < op.fields().size(); i++) {
            if (i > 0) sb.append(", ");
            var f = op.fields().get(i);
            sb.append(q(resolveColumn(e, f.column()))).append(" = @p").append(i);
            ps.add(binding(e, f, "p" + i));
        }
        String where =
                SemanticQuerySqlWriter.writeWhere(
                        op.filter(),
                        e,
                        "t0",
                        ps,
                        metadata,
                        com.foundgine.core.semantic.planning.AggregateExecutionStrategy.DEFAULT,
                        RelatedRowFilter.of(op.rowRules()));
        var restricted = restrict(where, op, e, ps);
        var enforcedTarget = restricted.equals(where) ? null : targetOf(op);
        where = restricted.replace("\"t0\".", table(e.effectiveStorageName()) + ".");
        sb.append(" WHERE ").append(where);
        sb.append(returningSql(e, op.returnFields()));
        return sealed(
                new SqlMutationPlan(
                sb.toString(), ps, returnBindings(e, op.returnFields()), null, NewValueCheck.of(op, e)),
                op,
                enforcedTarget);
    }

    private SqlMutationPlan compileDelete(MutationOperation op) {
        if (op.filter() == null) throw new IllegalArgumentException("Delete requires a filter.");
        var e = metadata.getEntity(op.entity().id());
        List<SqlParameterBinding> ps = new ArrayList<>();
        String where =
                SemanticQuerySqlWriter.writeWhere(
                        op.filter(),
                        e,
                        "t0",
                        ps,
                        metadata,
                        com.foundgine.core.semantic.planning.AggregateExecutionStrategy.DEFAULT,
                        RelatedRowFilter.of(op.rowRules()));
        var restricted = restrict(where, op, e, ps);
        var enforcedTarget = restricted.equals(where) ? null : targetOf(op);
        where = restricted.replace("\"t0\".", table(e.effectiveStorageName()) + ".");
        return sealed(
                new SqlMutationPlan(
                "DELETE FROM " + table(e.effectiveStorageName()) + " WHERE " + where,
                ps,
                List.of()),
                op,
                enforcedTarget);
    }

    private SqlParameterBinding binding(EntityMetadata e, MutationFieldValue f, String n) {
        var field =
                e.effectiveFields().stream()
                        .filter(x -> x.column() != null && x.column().columnId().equals(f.column()))
                        .findFirst()
                        .orElseThrow();
        return new SqlParameterBinding(n, f.value(), f.source(), null, field.clrType());
    }

    private List<MutationReturnBinding> appendReturning(
            StringBuilder sb, EntityMetadata e, List<FieldId> fs) {
        sb.append(returningSql(e, fs));
        return returnBindings(e, fs);
    }

    private String returningSql(EntityMetadata e, List<FieldId> fs) {
        var r = returnBindings(e, fs);
        if (r.isEmpty()) return "";
        StringBuilder s = new StringBuilder(" RETURNING ");
        for (int i = 0; i < r.size(); i++) {
            if (i > 0) s.append(", ");
            var f = findField(e, r.get(i).fieldId());
            s.append(q(resolveColumn(e, f.column().columnId())))
                    .append(" AS ")
                    .append(q(r.get(i).resultName()));
        }
        return s.toString();
    }

    private List<MutationReturnBinding> returnBindings(EntityMetadata e, List<FieldId> fs) {
        List<FieldId> requested =
                fs != null && !fs.isEmpty()
                        ? fs
                        : e.effectiveFields().stream()
                                .filter(f -> f.column() != null)
                                .map(FieldMetadata::id)
                                .toList();
        List<MutationReturnBinding> r = new ArrayList<>();
        for (var id : requested) r.add(new MutationReturnBinding(id, "r_" + id.value()));
        return r;
    }

    private FieldMetadata findField(EntityMetadata e, FieldId id) {
        return e.effectiveFields().stream()
                .filter(f -> f.id().equals(id))
                .findFirst()
                .orElseThrow(
                        () -> new IllegalArgumentException("Unknown return field '" + id + "'."));
    }

    private int firstFieldIndex(List<MutationFieldValue> fs, ColumnId c) {
        for (int i = 0; i < fs.size(); i++) if (fs.get(i).column().equals(c)) return i;
        return -1;
    }

    private String resolveColumn(EntityMetadata e, ColumnId id) {
        return e.columns().stream()
                .filter(c -> c.id().equals(id))
                .map(ColumnMetadata::effectiveStorageName)
                .findFirst()
                .orElseThrow(
                        () ->
                                new IllegalArgumentException(
                                        "Column '"
                                                + id.value()
                                                + "' is not registered on '"
                                                + e.name()
                                                + "'."));
    }

    private String resolveColumn(EntityMetadata e, FieldMetadata f) {
        if (f.column() == null)
            throw new IllegalArgumentException(
                    "Field '" + f.name() + "' has no storage column mapping.");
        return resolveColumn(e, f.column().columnId());
    }

    private static String q(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String table(String s) {
        return Arrays.stream(s.split("\\."))
                .filter(x -> !x.isBlank())
                .map(String::trim)
                .map(SqlMutationCompiler::q)
                .reduce((a, b) -> a + "." + b)
                .orElseThrow();
    }
}
