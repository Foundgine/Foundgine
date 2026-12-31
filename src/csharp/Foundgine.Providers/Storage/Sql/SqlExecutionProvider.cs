using System.Collections;
using Foundgine.Core.Abstractions;
using System.Data.Common;
using System.Diagnostics;
using Foundgine.Core.Execution;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Providers.Storage.Sql;

/// <summary>
/// Executes an already-compiled SQL plan against an ADO.NET connection.
/// Compilation and execution remain separate responsibilities.
/// </summary>
public sealed class SqlExecutionProvider : IExecutionProvider
{
    private readonly DbConnection _connection;
    private readonly DbTransaction? _transaction;

    /// <summary>Default for the most rows one query may return.</summary>
    public const int DefaultMaxRows = 10_000;

    private readonly int _maxRows;

    public SqlExecutionProvider(DbConnection connection, DbTransaction? transaction = null,
        int maxRows = DefaultMaxRows)
    {
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(maxRows);
        _maxRows = maxRows;
        _connection = connection ?? throw new ArgumentNullException(nameof(connection));
        _transaction = transaction;
    }

    public async Task<ExecutionResult> ExecuteAsync(
        ProviderPlan plan,
        ExecutionContext context,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(plan);
        if (plan is not SqlPlan sqlPlan)
            throw new ArgumentException("The SQL provider requires a SqlPlan.", nameof(plan));
        if (sqlPlan.Manifest is null)
            throw new InvalidOperationException("The SQL provider refuses to execute a plan without an execution manifest.");
        if (sqlPlan.AuthorizationBinding is null)
            throw new InvalidOperationException(
                "The SQL provider refuses to execute a provider plan without authorization provenance.");
        sqlPlan.EnsureCompilerProduced();

        var stopwatch = Stopwatch.StartNew();

        if (_connection.State != System.Data.ConnectionState.Open)
            await _connection.OpenAsync(cancellationToken);

        await using var command = _connection.CreateCommand();
        command.Transaction = _transaction;
        command.CommandText = sqlPlan.CommandText;
        foreach (var binding in sqlPlan.EffectiveParameters)
        {
            var parameter = command.CreateParameter();
            parameter.ParameterName = "@" + binding.Name;
            object? value = binding.Value;
            if (binding.ContextPath is { } contextPath)
            {
                if (!context.TryGetValue(contextPath, out value))
                    throw new InvalidOperationException(
                        $"Execution context does not contain authorization value '{contextPath}'.");

                // Forward pagination fetches one extra row so the provider can
                // determine HasNextPage without changing the requested page size.
                if (string.Equals(contextPath, ExecutionContextKeys.PaginationLimit, StringComparison.Ordinal) &&
                    sqlPlan.Pagination is not null &&
                    value is not null)
                {
                    value = Convert.ToInt32(value, System.Globalization.CultureInfo.InvariantCulture) + 1;
                }
            }

            parameter.Value = value ?? DBNull.Value;
            command.Parameters.Add(parameter);
        }

        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        ValidateResultShape(
            sqlPlan.Columns.Select(x => x.ResultName).ToArray(),
            Enumerable.Range(0, reader.FieldCount).Select(reader.GetName).ToArray());
        var rows = new List<ExecutionRow>();
        var moreRoots = false;

        while (await reader.ReadAsync(cancellationToken))
        {
            var values = new Dictionary<string, object?>(StringComparer.Ordinal);
            var cells = new Dictionary<ExecutionCellKey, object?>();

            for (var i = 0; i < reader.FieldCount; i++)
            {
                var name = reader.GetName(i);
                var value = reader.IsDBNull(i) ? null : reader.GetValue(i);
                values[name] = value;

                var binding = sqlPlan.Columns.FirstOrDefault(x =>
                    string.Equals(x.ResultName, name, StringComparison.Ordinal));

                if (binding is not null)
                {
                    cells[new ExecutionCellKey(
                        binding.NodeId,
                        binding.EntityId,
                        binding.FieldId)] = value;
                }
            }

            rows.Add(new ExecutionRow(values, cells));

            // Over the cap is allowed only for the lookahead root, which is not returned.
            if (rows.Count > _maxRows)
            {
                if (sqlPlan.Pagination is { } page &&
                    TrimToPage(rows, page, PageSize(page, context)) && rows.Count <= _maxRows)
                {
                    moreRoots = true;
                    break;
                }

                // Rows are never cut off: that would hand back a root without all of its children.
                throw new InvalidOperationException(
                    $"sql.rows.limit: the query returned more than {_maxRows} rows.");
            }
        }

        ExecutionPageInfo? pageInfo = null;
        if (sqlPlan.Pagination is { } paging)
        {
            var first = PageSize(paging, context);
            var hasCursor = paging.After is not null;
            if (context.TryGetValue(ExecutionContextKeys.PaginationHasCursor, out var cursorValue) &&
                cursorValue is bool runtimeCursor)
                hasCursor = runtimeCursor;

            var hasNext = TrimToPage(rows, paging, first) || moreRoots;
            string? start = null;
            string? end = null;
            if (rows.Count > 0)
            {
                var firstValues = paging.CursorValues
                    .Select(binding => rows[0].Values[binding.ResultName])
                    .ToArray();
                var lastValues = paging.CursorValues
                    .Select(binding => rows[^1].Values[binding.ResultName])
                    .ToArray();

                if (firstValues.Any(value => value is null) || lastValues.Any(value => value is null))
                    throw new InvalidOperationException("Cursor ordering fields cannot contain null values.");

                start = Query.CursorCodec.Encode(firstValues);
                end = Query.CursorCodec.Encode(lastValues);
            }

            pageInfo = new ExecutionPageInfo(start, end, hasNext, hasCursor);
        }

        stopwatch.Stop();
        var evidence = ExecutionEvidenceFactory.Create(
            "sql",
            ExecutionEvidenceFactory.Hash(BuildPlanFingerprint(sqlPlan)),
            sqlPlan.Authorization?.Select(x => x.NodeId) ?? [],
            rows.Count,
            stopwatch.ElapsedMilliseconds,
            sqlPlan.CommandText);

        return new ExecutionResult(rows, pageInfo, evidence);
    }

    /// <summary>
    /// Enforces the declared projection at the materialization boundary. This detects
    /// unexpected, omitted, or ambiguous result columns before any row is exposed.
    /// It is not a proof that the SQL expression behind an expected alias is equivalent
    /// to the corresponding semantic field; that requires dialect-aware compiler assurance.
    /// </summary>
    internal static void ValidateResultShape(
        IReadOnlyCollection<string> expectedNames,
        IReadOnlyCollection<string> actualNames)
    {
        if (expectedNames.Any(string.IsNullOrWhiteSpace) || actualNames.Any(string.IsNullOrWhiteSpace))
            throw new InvalidOperationException("SQL result columns must have non-empty aliases.");
        if (expectedNames.Count != expectedNames.Distinct(StringComparer.Ordinal).Count())
            throw new InvalidOperationException("The authorized SQL projection contains duplicate result aliases.");
        if (actualNames.Count != actualNames.Distinct(StringComparer.Ordinal).Count())
            throw new InvalidOperationException("The SQL result contains duplicate column aliases; materialization was rejected.");
        var expected = expectedNames.ToHashSet(StringComparer.Ordinal);
        var actual = actualNames.ToHashSet(StringComparer.Ordinal);
        if (!expected.SetEquals(actual))
        {
            var unexpected = actual.Except(expected, StringComparer.Ordinal).ToArray();
            var missing = expected.Except(actual, StringComparer.Ordinal).ToArray();
            throw new InvalidOperationException(
                $"SQL result shape does not match the authorized projection. Unexpected=[{string.Join(",", unexpected)}]; Missing=[{string.Join(",", missing)}].");
        }
    }

    private static int PageSize(SqlPaginationPlan paging, ExecutionContext context) =>
        context.TryGetValue(ExecutionContextKeys.PaginationLimit, out var limit) && limit is not null
            ? Convert.ToInt32(limit, System.Globalization.CultureInfo.InvariantCulture)
            : paging.First;

    // A page counts root rows. Joined children repeat a root's cursor values on adjacent rows, and those
    // values include its primary key, so a change in them starts the next root.
    private static bool TrimToPage(List<ExecutionRow> rows, SqlPaginationPlan paging, int first)
    {
        var roots = 0;
        for (var i = 0; i < rows.Count; i++)
        {
            if (i > 0 && paging.CursorValues.All(c => StructuralComparisons.StructuralEqualityComparer.Equals(
                    rows[i - 1].Values[c.ResultName], rows[i].Values[c.ResultName])))
                continue;
            if (++roots <= first) continue;
            rows.RemoveRange(i, rows.Count - i);
            return true;
        }

        return false;
    }

    private static string BuildPlanFingerprint(SqlPlan plan)
    {
        var columns = string.Join(";", plan.Columns.Select(x =>
            $"{x.ResultName}|{x.EntityId.Value}|{x.FieldId.Value}|{x.ColumnName}|{x.NodeId}|{x.IsCursor}"));
        var authorization = string.Join(";", plan.Authorization?.Select(x =>
            $"{x.NodeId}|{x.Predicate}") ?? []);
        return $"{plan.CommandText}|{columns}|{authorization}";
    }
}
