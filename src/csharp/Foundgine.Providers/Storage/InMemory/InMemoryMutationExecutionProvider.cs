using System.Collections;
using System.Globalization;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Execution.Security;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql.Mutation;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Providers.Storage.InMemory;

/// <summary>
/// Executes mutations over an <see cref="InMemoryDataSet"/> with the same row rules as the SQL providers. A batch is
/// atomic: it is applied to a copy and published only when every operation succeeded. Anything it cannot evaluate
/// exactly (relationship or aggregate filters, mismatched value types) is refused.
/// </summary>
public sealed class InMemoryMutationExecutionProvider : IMutationBatchExecutionProvider, IMutationRowRuleProvider,
    IMutationSecurityConformanceEvaluator
{
    private readonly IMetadataProvider _metadata;
    private readonly InMemoryDataSet _data;

    public InMemoryMutationExecutionProvider(IMetadataProvider metadata, InMemoryDataSet data)
    {
        _metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        _data = data ?? throw new ArgumentNullException(nameof(data));
    }

    public MutationSecurityConformanceResult Evaluate(ExecutionMutationIR ir)
    {
        ArgumentNullException.ThrowIfNull(ir);
        // Values are never turned into command text, a batch is published only when every operation succeeded, and
        // one lock on the data set is held from reading a row until the batch is published.
        return new MutationSecurityConformanceResult(
            GetType().FullName ?? GetType().Name,
            [
                Foundgine.Core.Semantic.Security.SecurityInvariantIds.ParameterizedValues,
                Foundgine.Core.Semantic.Security.SecurityInvariantIds.AtomicMutation,
                Foundgine.Core.Semantic.Security.SecurityInvariantIds.MutationRowLocking
            ],
            []);
    }

    public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, ExecutionContext context) =>
        ExecuteBatch(ir, context, CancellationToken.None);

    public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, ExecutionContext context,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(ir);
        ArgumentNullException.ThrowIfNull(context);
        if (context.HasVersionFence)
            throw new InvalidOperationException(
                "Version-fenced mutations are not supported by the in-memory provider.");

        // Every new-value rule is checked before the first write, as in the SQL providers.
        NewValueCheck.RequireAll(
            ir.Operations.SelectMany(op => NewValueCheck.Of(op, _metadata.GetEntity(op.Entity.Id))).ToArray(),
            context);

        lock (_data.SyncRoot)
        {
            var tables = new Dictionary<EntityId, List<InMemoryRow>>();
            var results = new List<MutationResult>();
            foreach (var op in ir.Operations)
            {
                cancellationToken.ThrowIfCancellationRequested();
                var entity = _metadata.GetEntity(op.Entity.Id);
                if (!tables.TryGetValue(entity.EntityId, out var table))
                    tables[entity.EntityId] = table = [.. _data.Get(entity.EntityId)];
                results.Add(Apply(op, entity, table, results, context));
            }

            foreach (var (entityId, table) in tables) _data.Replace(entityId, table);
            return new MutationBatchResult(results);
        }
    }

    private MutationResult Apply(MutationOperation op, EntityMetadata entity, List<InMemoryRow> table,
        IReadOnlyList<MutationResult> results, ExecutionContext context)
    {
        var values = new Dictionary<FieldId, object?>();
        foreach (var field in op.Fields)
        {
            var target = ByColumn(entity, field.Column);
            var value = field.Value;
            if (field.Source is { } source &&
                (source.SourceOperationIndex < 0 || source.SourceOperationIndex >= results.Count ||
                 results[source.SourceOperationIndex].ReturnedValues is not { } returned ||
                 !returned.TryGetValue(source.SourceField, out value)))
                throw Refused($"A value for '{entity.Name}' refers to a result that was not returned.");
            values[target.Id] = Convert(value, target);
        }

        switch (op.Kind)
        {
            case MutationKind.Create:
                return Insert(op, entity, table, values);

            case MutationKind.Upsert:
            {
                var conflicts = (op.ConflictColumns ?? (entity.PrimaryKey is { } key ? [key.ColumnId] : []))
                    .Select(column => ByColumn(entity, column).Id).ToArray();
                if (conflicts.Length == 0) throw Refused($"Upsert '{entity.Name}' has no conflict identity.");
                var index = table.FindIndex(row => conflicts.All(id =>
                    values.TryGetValue(id, out var wanted) && wanted is not null &&
                    Same(Read(row, id), wanted)));
                if (index < 0) return Insert(op, entity, table, values);
                // Nothing to update is SQL's DO NOTHING: no row is affected.
                if (values.Keys.All(conflicts.Contains) || !Permitted(op, entity, table[index], context))
                    return Result(op, []);
                table[index] = With(entity, table[index], values);
                RequireUniqueKey(entity, table, index);
                return Result(op, [table[index]]);
            }

            case MutationKind.Update:
            case MutationKind.Delete:
            {
                var filter = op.Filter ?? throw Refused($"{op.Kind} on '{entity.Name}' requires a filter.");
                RequireSupported(filter, entity);
                var matched = Enumerable.Range(0, table.Count)
                    .Where(i => InMemoryCompiler.EvaluateFilter(filter, table[i], entity.EntityId) &&
                                Permitted(op, entity, table[i], context))
                    .ToArray();
                if (op.Kind == MutationKind.Delete)
                {
                    var removed = matched.Select(i => table[i]).ToArray();
                    for (var i = matched.Length - 1; i >= 0; i--) table.RemoveAt(matched[i]);
                    return Result(op, removed);
                }

                foreach (var i in matched) table[i] = With(entity, table[i], values);
                foreach (var i in matched) RequireUniqueKey(entity, table, i);
                return Result(op, matched.Select(i => table[i]).ToArray());
            }

            default:
                throw Refused($"Unsupported mutation kind '{op.Kind}'.");
        }
    }

    private MutationResult Insert(MutationOperation op, EntityMetadata entity, List<InMemoryRow> table,
        Dictionary<FieldId, object?> values)
    {
        if (entity.PrimaryKey is { } key)
        {
            var id = ByColumn(entity, key.ColumnId);
            var type = Nullable.GetUnderlyingType(id.ClrType) ?? id.ClrType;
            if (!values.TryGetValue(id.Id, out var supplied) || supplied is null)
            {
                if (type != typeof(int) && type != typeof(long))
                    throw Refused($"Create on '{entity.Name}' needs a primary key value.");
                var last = table.Select(row => Read(row, id.Id)).Where(x => x is not null)
                    .Select(x => System.Convert.ToInt64(x, CultureInfo.InvariantCulture)).DefaultIfEmpty(0).Max();
                values[id.Id] = Convert(checked(last + 1), id);
            }
        }

        table.Add(new InMemoryRow(entity.EntityId, values));
        RequireUniqueKey(entity, table, table.Count - 1);
        return Result(op, [table[^1]]);
    }

    private static MutationResult Result(MutationOperation op, IReadOnlyList<InMemoryRow> rows)
    {
        if (op.ReturnFields is not { Count: > 0 } fields) return new MutationResult(rows.Count, new Dictionary<FieldId, object?>());
        // As in the sequential SQL provider, a returning operation reports its first row.
        return rows.Count == 0
            ? new MutationResult(0, new Dictionary<FieldId, object?>())
            : new MutationResult(1, fields.ToDictionary(field => field, field => Read(rows[0], field)));
    }

    private static bool Permitted(MutationOperation op, EntityMetadata entity, InMemoryRow row,
        ExecutionContext context) =>
        op.RowRules?.Target is not { } rule ||
        RowRuleEvaluator.Evaluate(rule,
            name => Read(row, entity.EffectiveFields.FirstOrDefault(x => x.Name == name)?.Id
                              ?? throw Refused($"Row rule member '{entity.Name}.{name}' has no field mapping.")),
            path => context.TryGetValue(path, out var value)
                ? value
                : throw new InvalidOperationException(
                    $"Execution context does not contain authorization value '{path}'.")) == true;

    private static void RequireSupported(SemanticFilterExpression filter, EntityMetadata entity)
    {
        switch (filter)
        {
            case SemanticAndFilter and:
                foreach (var part in and.Expressions) RequireSupported(part, entity);
                break;
            case SemanticOrFilter or:
                foreach (var part in or.Expressions) RequireSupported(part, entity);
                break;
            case SemanticFieldFilter field:
                var target = entity.EffectiveFields.FirstOrDefault(x => x.Id == field.Field)
                             ?? throw Refused($"Unknown filter field on '{entity.Name}'.");
                if (field.Operator != SemanticFilterOperator.In) Convert(field.Value, target);
                else if (field.Value is IEnumerable list and not string)
                    foreach (var item in list) Convert(item, target);
                else throw Refused($"'In' on '{entity.Name}' needs a list.");
                break;
            default:
                throw Refused($"The in-memory provider cannot apply a {filter.GetType().Name} to a write.");
        }
    }

    // A value that would need rounding or parsing is refused rather than guessed.
    private static object? Convert(object? value, FieldMetadata field)
    {
        if (value is null) return null;
        var type = Nullable.GetUnderlyingType(field.ClrType) ?? field.ClrType;
        if (type.IsInstanceOfType(value)) return value;
        if (InMemoryCompiler.IsNumber(value))
        {
            try
            {
                var converted = System.Convert.ChangeType(value, type, CultureInfo.InvariantCulture);
                if (InMemoryCompiler.IsNumber(converted) && Same(converted, value)) return converted;
            }
            catch (Exception e) when (e is OverflowException or InvalidCastException or FormatException)
            {
            }
        }

        throw Refused($"A value does not match the type of field '{field.Name}'.");
    }

    private static bool Same(object? left, object? right) => InMemoryCompiler.SameScalar(left, right);

    private static object? Read(InMemoryRow row, FieldId field) =>
        row.Values.TryGetValue(field, out var value) ? value : null;

    private static InMemoryRow With(EntityMetadata entity, InMemoryRow row, Dictionary<FieldId, object?> changes)
    {
        var values = new Dictionary<FieldId, object?>(row.Values);
        foreach (var (field, value) in changes) values[field] = value;
        return new InMemoryRow(entity.EntityId, values);
    }

    private static void RequireUniqueKey(EntityMetadata entity, List<InMemoryRow> table, int index)
    {
        if (entity.PrimaryKey is not { } key) return;
        var id = ByColumn(entity, key.ColumnId).Id;
        var value = Read(table[index], id);
        if (value is null || table.Where((row, i) => i != index && Same(Read(row, id), value)).Any())
            throw Refused($"Primary key of '{entity.Name}' must be unique and present.");
    }

    private static FieldMetadata ByColumn(EntityMetadata entity, ColumnId column) =>
        entity.EffectiveFields.FirstOrDefault(x => x.Column is { } c && c.ColumnId == column)
        ?? throw Refused($"No field of '{entity.Name}' maps to a written column.");

    // Nothing is published before the whole batch succeeds, so a failure is always "not applied".
    private static MutationNotAppliedException Refused(string message) => new(message);
}
