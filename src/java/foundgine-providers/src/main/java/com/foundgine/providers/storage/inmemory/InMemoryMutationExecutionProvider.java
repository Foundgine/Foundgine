package com.foundgine.providers.storage.inmemory;

import com.foundgine.core.abstractions.ColumnId;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.mutation.*;
import com.foundgine.core.execution.security.RowRuleEvaluator;
import com.foundgine.core.semantic.security.SecurityInvariantIds;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.providers.storage.sql.mutation.NewValueCheck;

import java.math.BigDecimal;
import java.util.*;

/**
 * Executes mutations over an {@link InMemoryDataSet} with the same row rules as the SQL providers. A batch is atomic: it
 * is applied to a copy and published only when every operation succeeded. Anything it cannot evaluate exactly
 * (relationship or aggregate filters, mismatched value types) is refused.
 */
public final class InMemoryMutationExecutionProvider
        implements IMutationBatchExecutionProvider,
                IMutationRowRuleProvider,
                IMutationSecurityConformanceEvaluator {
    private final IMetadataProvider metadata;
    private final InMemoryDataSet data;

    public InMemoryMutationExecutionProvider(IMetadataProvider metadata, InMemoryDataSet data) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.data = Objects.requireNonNull(data, "data");
    }

    @Override
    public MutationSecurityConformanceResult evaluate(ExecutionMutationIR ir) {
        Objects.requireNonNull(ir, "ir");
        // Values are never turned into command text, a batch is published only when every operation succeeded, and
        // one lock on the data set is held from reading a row until the batch is published.
        return new MutationSecurityConformanceResult(
                getClass().getName(),
                List.of(
                        SecurityInvariantIds.PARAMETERIZED_VALUES,
                        SecurityInvariantIds.ATOMIC_MUTATION,
                        SecurityInvariantIds.MUTATION_ROW_LOCKING),
                List.of());
    }

    @Override
    public MutationBatchResult executeBatch(ExecutionMutationIR ir, ExecutionContext context) {
        return executeBatch(ir, context, CancellationToken.NONE);
    }

    @Override
    public MutationBatchResult executeBatch(
            ExecutionMutationIR ir, ExecutionContext context, CancellationToken cancellationToken) {
        Objects.requireNonNull(ir, "ir");
        Objects.requireNonNull(context, "context");
        if (context.hasVersionFence())
            throw new IllegalStateException(
                    "Version-fenced mutations are not supported by the in-memory provider.");

        // Every new-value rule is checked before the first write, as in the SQL providers.
        var checks = new ArrayList<NewValueCheck>();
        for (var op : ir.operations())
            checks.addAll(NewValueCheck.of(op, metadata.getEntity(op.entity().id())));
        NewValueCheck.requireAll(checks, context);

        synchronized (data) {
            var tables = new LinkedHashMap<EntityId, List<InMemoryRow>>();
            var results = new ArrayList<MutationResult>();
            for (var op : ir.operations()) {
                cancellationToken.throwIfCancellationRequested();
                var entity = metadata.getEntity(op.entity().id());
                var table =
                        tables.computeIfAbsent(
                                entity.entityId(), id -> new ArrayList<>(data.get(id)));
                results.add(apply(op, entity, table, results, context));
            }
            tables.forEach(data::replace);
            return new MutationBatchResult(results);
        }
    }

    private MutationResult apply(
            MutationOperation op,
            EntityMetadata entity,
            List<InMemoryRow> table,
            List<MutationResult> results,
            ExecutionContext context) {
        var values = new LinkedHashMap<FieldId, Object>();
        for (var field : op.fields()) {
            var target = byColumn(entity, field.column());
            var value = field.value();
            var source = field.source();
            if (source != null) {
                var index = source.sourceOperationIndex();
                var returned =
                        index >= 0 && index < results.size()
                                ? results.get(index).returnedValues()
                                : null;
                if (returned == null || !returned.containsKey(source.sourceField()))
                    throw refused(
                            "A value for '"
                                    + entity.name()
                                    + "' refers to a result that was not returned.");
                value = returned.get(source.sourceField());
            }
            values.put(target.id(), convert(value, target));
        }

        return switch (op.kind()) {
            case CREATE -> insert(op, entity, table, values);
            case UPSERT -> upsert(op, entity, table, values, context);
            case UPDATE, DELETE -> change(op, entity, table, values, context);
        };
    }

    private MutationResult upsert(
            MutationOperation op,
            EntityMetadata entity,
            List<InMemoryRow> table,
            Map<FieldId, Object> values,
            ExecutionContext context) {
        var columns =
                op.conflictColumns() != null
                        ? op.conflictColumns()
                        : entity.primaryKey() == null
                                ? List.<ColumnId>of()
                                : List.of(entity.primaryKey().columnId());
        if (columns.isEmpty())
            throw refused("Upsert '" + entity.name() + "' has no conflict identity.");
        var conflicts = columns.stream().map(c -> byColumn(entity, c).id()).toList();
        for (int i = 0; i < table.size(); i++) {
            var row = table.get(i);
            if (!conflicts.stream()
                    .allMatch(
                            id ->
                                    values.get(id) != null
                                            && InMemoryCompiler.sameScalar(
                                                    row.values().get(id), values.get(id))))
                continue;
            // Nothing to update is SQL's DO NOTHING: no row is affected.
            if (conflicts.containsAll(values.keySet()) || !permitted(op, entity, row, context))
                return result(op, List.of());
            table.set(i, with(entity, row, values));
            requireUniqueKey(entity, table, i);
            return result(op, List.of(table.get(i)));
        }
        return insert(op, entity, table, values);
    }

    private MutationResult change(
            MutationOperation op,
            EntityMetadata entity,
            List<InMemoryRow> table,
            Map<FieldId, Object> values,
            ExecutionContext context) {
        var filter = op.filter();
        if (filter == null)
            throw refused(op.kind() + " on '" + entity.name() + "' requires a filter.");
        requireSupported(filter, entity);
        var matched = new ArrayList<Integer>();
        for (int i = 0; i < table.size(); i++)
            if (InMemoryCompiler.evaluateFilter(filter, table.get(i))
                    && permitted(op, entity, table.get(i), context)) matched.add(i);

        if (op.kind() == MutationKind.DELETE) {
            var removed = matched.stream().map(table::get).toList();
            for (int i = matched.size() - 1; i >= 0; i--) table.remove((int) matched.get(i));
            return result(op, removed);
        }
        for (int i : matched) table.set(i, with(entity, table.get(i), values));
        for (int i : matched) requireUniqueKey(entity, table, i);
        return result(op, matched.stream().map(table::get).toList());
    }

    private MutationResult insert(
            MutationOperation op,
            EntityMetadata entity,
            List<InMemoryRow> table,
            Map<FieldId, Object> values) {
        if (entity.primaryKey() != null) {
            var id = byColumn(entity, entity.primaryKey().columnId());
            if (values.get(id.id()) == null) {
                var type = box(id.clrType());
                if (type != Integer.class && type != Long.class)
                    throw refused("Create on '" + entity.name() + "' needs a primary key value.");
                long last = 0;
                for (var row : table)
                    if (row.values().get(id.id()) instanceof Number n)
                        last = Math.max(last, n.longValue());
                values.put(id.id(), convert(Math.addExact(last, 1), id));
            }
        }
        table.add(new InMemoryRow(entity.entityId(), values));
        requireUniqueKey(entity, table, table.size() - 1);
        return result(op, List.of(table.get(table.size() - 1)));
    }

    private static MutationResult result(MutationOperation op, List<InMemoryRow> rows) {
        var fields = op.returnFields();
        if (fields == null || fields.isEmpty())
            return new MutationResult(rows.size(), new LinkedHashMap<>());
        // As in the sequential SQL provider, a returning operation reports its first row.
        var returned = new LinkedHashMap<FieldId, Object>();
        if (!rows.isEmpty())
            for (var field : fields) returned.put(field, rows.get(0).values().get(field));
        return new MutationResult(rows.isEmpty() ? 0 : 1, returned);
    }

    private static boolean permitted(
            MutationOperation op,
            EntityMetadata entity,
            InMemoryRow row,
            ExecutionContext context) {
        if (op.rowRules() == null || op.rowRules().target() == null) return true;
        return Boolean.TRUE.equals(
                RowRuleEvaluator.evaluate(
                        op.rowRules().target(),
                        name ->
                                row.values()
                                        .get(
                                                entity.effectiveFields().stream()
                                                        .filter(x -> x.name().equals(name))
                                                        .findFirst()
                                                        .orElseThrow(
                                                                () ->
                                                                        refused(
                                                                                "Row rule member '"
                                                                                        + name
                                                                                        + "' has no"
                                                                                        + " field"
                                                                                        + " mapping."))
                                                        .id()),
                        path -> {
                            if (!context.effectiveValues().containsKey(path))
                                throw new IllegalStateException(
                                        "Execution context does not contain authorization value '"
                                                + path
                                                + "'.");
                            return context.effectiveValues().get(path);
                        }));
    }

    private static void requireSupported(SemanticFilterExpression filter, EntityMetadata entity) {
        if (filter instanceof SemanticAndFilter and) {
            and.expressions().forEach(x -> requireSupported(x, entity));
        } else if (filter instanceof SemanticOrFilter or) {
            or.expressions().forEach(x -> requireSupported(x, entity));
        } else if (filter instanceof SemanticFieldFilter field) {
            var target =
                    entity.effectiveFields().stream()
                            .filter(x -> x.id().equals(field.field()))
                            .findFirst()
                            .orElseThrow(
                                    () -> refused("Unknown filter field on '" + entity.name() + "'."));
            if (field.operator() != SemanticFilterOperator.IN) convert(field.value(), target);
            else if (field.value() instanceof Collection<?> list)
                list.forEach(x -> convert(x, target));
            else throw refused("'IN' on '" + entity.name() + "' needs a list.");
        } else {
            throw refused(
                    "The in-memory provider cannot apply a "
                            + filter.getClass().getSimpleName()
                            + " to a write.");
        }
    }

    // A value that would need rounding or parsing is refused rather than guessed.
    private static Object convert(Object value, FieldMetadata field) {
        if (value == null) return null;
        var type = box(field.clrType());
        if (type.isInstance(value)) return value;
        if (value instanceof Number number) {
            Object converted =
                    type == Integer.class
                            ? (Object) number.intValue()
                            : type == Long.class
                                    ? (Object) number.longValue()
                                    : type == BigDecimal.class
                                            ? new BigDecimal(number.toString())
                                            : type == Double.class
                                                    ? (Object) number.doubleValue()
                                                    : null;
            if (converted != null && InMemoryCompiler.sameScalar(converted, value))
                return converted;
        }
        throw refused("A value does not match the type of field '" + field.name() + "'.");
    }

    private static Class<?> box(Class<?> type) {
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == boolean.class) return Boolean.class;
        return type;
    }

    private static InMemoryRow with(
            EntityMetadata entity, InMemoryRow row, Map<FieldId, Object> changes) {
        var values = new LinkedHashMap<>(row.values());
        values.putAll(changes);
        return new InMemoryRow(entity.entityId(), values);
    }

    private static void requireUniqueKey(
            EntityMetadata entity, List<InMemoryRow> table, int index) {
        if (entity.primaryKey() == null) return;
        var id = byColumn(entity, entity.primaryKey().columnId()).id();
        var value = table.get(index).values().get(id);
        for (int i = 0; value != null && i < table.size(); i++)
            if (i != index && InMemoryCompiler.sameScalar(table.get(i).values().get(id), value))
                value = null;
        if (value == null)
            throw refused("Primary key of '" + entity.name() + "' must be unique and present.");
    }

    private static FieldMetadata byColumn(EntityMetadata entity, ColumnId column) {
        return entity.effectiveFields().stream()
                .filter(x -> x.column() != null && x.column().columnId().equals(column))
                .findFirst()
                .orElseThrow(
                        () ->
                                refused(
                                        "No field of '"
                                                + entity.name()
                                                + "' maps to a written column."));
    }

    // Nothing is published before the whole batch succeeds, so a failure is always "not applied".
    private static MutationNotAppliedException refused(String message) {
        return new MutationNotAppliedException(message);
    }
}
