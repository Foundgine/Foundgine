// UNCOMPILED: written without a .NET SDK in the sandbox. Port of src/federation/python/foundgine_federation_sync/store.py.
using System.Data.Common;
using System.Globalization;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Owner-side persistence: the entity change and its outbox event commit in one database transaction. Every write names its tenant;
/// rows are keyed by (tenant, business key) and there is no default tenant on this path.
/// </summary>
public sealed class OwnerStore(SyncPlan plan, string serviceId, DbConnection connection, string instance)
{
    private readonly JsonObject service = plan.Service(serviceId);

    public static void WriteOutbox(Unit unit, SyncPlan plan, JsonObject service, JsonObject evt)
    {
        var args = new Args();
        var sql = $"INSERT INTO {Sql.Q(service.Str("schema"), service["outbox"]!.Str("table"))} " +
                  $"(id, {Sql.Q(plan.TenantColumn)}, aggregate_type, aggregate_id, event_key, event_type, topic, payload) VALUES (" +
                  string.Join(", ", args.Add(evt.Str("id"), "uuid"), args.Add(evt.Str("tenant")),
                      args.Add($"{evt["model"]!.Str("name")}@{evt["model"]!.Str("version")}"), args.Add(evt["aggregate"]!.Str("id")),
                      args.Add(Tenancy.MessageKey(evt.Str("tenant"), evt["aggregate"]!.Str("id"))), args.Add(evt.Str("type")),
                      args.Add(service["events"]!.Str("topic")), args.Add(evt.ToJsonString(), "jsonb")) + ")";
        unit.Exec(sql, args);
    }

    private Dictionary<string, object?> Row(JsonObject table, IReadOnlyDictionary<string, object?> data)
    {
        var columns = table["columns"].Objects().ToList();
        var missing = table["key"].Strings().Where(k => !data.TryGetValue(k, out var v) || v is null || (v is string s && s.Length == 0)).ToList();
        if (missing.Count > 0) throw new ArgumentException($"{table.Str("model")}: key [{string.Join(", ", missing)}] is required");
        var unknown = data.Keys.Except(columns.Select(c => c.Str("property"))).Order(StringComparer.Ordinal).ToList();
        if (unknown.Count > 0) throw new ArgumentException($"{table.Str("model")}: unknown properties [{string.Join(", ", unknown)}]");
        return columns.ToDictionary(c => c.Str("property"), c => Values.Normalize(c, data.GetValueOrDefault(c.Str("property"))));
    }

    private string KeyFilter(JsonObject table, Args args, string tenant, IReadOnlyList<object?> keyValues)
    {
        var parts = new List<string> { $"{Sql.Q(plan.TenantColumn)} = {args.Add(tenant)}" };
        var keyColumns = table["key"].Strings().Select(k => table["columns"].Objects().First(c => c.Str("property") == k)).ToList();
        for (var i = 0; i < keyColumns.Count; i++)
            parts.Add($"{Sql.Q(keyColumns[i].Str("column"))} = {Values.Bind(args, keyColumns[i], keyValues[i])}");
        return string.Join(" AND ", parts);
    }

    private (Dictionary<string, object?> Row, long Version)? Select(Unit unit, JsonObject table, string tenant, IReadOnlyList<object?> keyValues)
    {
        var args = new Args();
        var columns = table["columns"].Objects().ToList();
        var sql = $"SELECT {string.Join(", ", columns.Select(Values.ReadExpression))}, row_version FROM " +
                  $"{Sql.Q(table.Str("schema"), table.Str("table"))} WHERE {KeyFilter(table, args, tenant, keyValues)} FOR UPDATE";
        var record = unit.One(sql, args);
        if (record is null) return null;
        var row = columns.Select((c, i) => (c.Str("property"), Values.FromDb(c, record[i]))).ToDictionary(p => p.Item1, p => p.Item2);
        return (row, Convert.ToInt64(record[^1], CultureInfo.InvariantCulture));
    }

    /// <summary>Insert or update one row of <paramref name="tenant"/> and append its <c>upserted</c> event; null when nothing changed.</summary>
    public JsonObject? Upsert(string model, IReadOnlyDictionary<string, object?> data, string? correlationId = null, string? tenant = null)
    {
        tenant = Tenancy.Check(tenant);
        var table = plan.Table(plan.ModelId(service, model));
        var row = Row(table, data);
        var keyValues = table["key"].Strings().Select(k => row[k]).ToList();
        var columns = table["columns"].Objects().ToList();
        using var unit = new Unit(connection);
        var current = Select(unit, table, tenant, keyValues);
        var target = Sql.Q(table.Str("schema"), table.Str("table"));
        long version;
        if (current is null)
        {
            var args = new Args();
            var names = new List<string> { Sql.Q(plan.TenantColumn) };
            var placeholders = new List<string> { args.Add(tenant) };
            foreach (var c in columns) { names.Add(Sql.Q(c.Str("column"))); placeholders.Add(Values.Bind(args, c, row[c.Str("property")])); }
            unit.Exec($"INSERT INTO {target} ({string.Join(", ", names)}) VALUES ({string.Join(", ", placeholders)})", args);
            version = 1;
        }
        else
        {
            if (Values.Same(current.Value.Row, row)) return null;
            var args = new Args();
            var keys = table["key"].Strings().ToHashSet(StringComparer.Ordinal);
            var assignments = columns.Where(c => !keys.Contains(c.Str("property")))
                .Select(c => $"{Sql.Q(c.Str("column"))} = {Values.Bind(args, c, row[c.Str("property")])}");
            var sql = $"UPDATE {target} SET {string.Join(", ", assignments)}, row_version = row_version + 1, updated_at = now() " +
                      $"WHERE {KeyFilter(table, args, tenant, keyValues)} RETURNING row_version";
            version = Convert.ToInt64(unit.One(sql, args)![0], CultureInfo.InvariantCulture);
        }
        var evt = Envelope.Build(table.Str("model"), "upserted", service, instance, Values.AggregateId(table, row), version,
            Values.ToJson(table, row), correlationId, null, tenant);
        WriteOutbox(unit, plan, service, evt);
        unit.Commit();
        return evt;
    }

    public JsonObject? Delete(string model, IReadOnlyDictionary<string, object?> key, string? correlationId = null, string? tenant = null)
    {
        tenant = Tenancy.Check(tenant);
        var table = plan.Table(plan.ModelId(service, model));
        var columns = table["columns"].Objects().ToList();
        var keyValues = table["key"].Strings()
            .Select(k => Values.Normalize(columns.First(c => c.Str("property") == k), key.GetValueOrDefault(k))).ToList();
        using var unit = new Unit(connection);
        var current = Select(unit, table, tenant, keyValues);
        if (current is null) return null;
        var args = new Args();
        unit.Exec($"DELETE FROM {Sql.Q(table.Str("schema"), table.Str("table"))} WHERE {KeyFilter(table, args, tenant, keyValues)}", args);
        // The delete event carries the last state (join values) and a version above the last write.
        var evt = Envelope.Build(table.Str("model"), "deleted", service, instance, Values.AggregateId(table, current.Value.Row),
            current.Value.Version + 1, Values.ToJson(table, current.Value.Row), correlationId, null, tenant);
        WriteOutbox(unit, plan, service, evt);
        unit.Commit();
        return evt;
    }

    /// <summary>Initial load / reconciliation: one <c>snapshot</c> event per current row, at the row's current version.</summary>
    public int Snapshot(string? model = null, string? correlationId = null, string? tenant = null)
    {
        if (tenant is not null) tenant = Tenancy.Check(tenant);
        var tables = model is not null ? [plan.Table(plan.ModelId(service, model))] : service["tables"].Objects().ToList();
        var count = 0;
        using var unit = new Unit(connection);
        foreach (var table in tables)
        {
            var columns = table["columns"].Objects().ToList();
            var args = new Args();
            var order = string.Join(", ", new[] { plan.TenantColumn }.Concat(table["keyColumns"].Strings()).Select(Sql.Q));
            var sql = $"SELECT {Sql.Q(plan.TenantColumn)}, {string.Join(", ", columns.Select(Values.ReadExpression))}, row_version " +
                      $"FROM {Sql.Q(table.Str("schema"), table.Str("table"))}";
            if (tenant is not null) sql += $" WHERE {Sql.Q(plan.TenantColumn)} = {args.Add(tenant)}";
            foreach (var record in unit.Query(sql + " ORDER BY " + order, args))
            {
                var row = columns.Select((c, i) => (c.Str("property"), Values.FromDb(c, record[i + 1]))).ToDictionary(p => p.Item1, p => p.Item2);
                WriteOutbox(unit, plan, service, Envelope.Build(table.Str("model"), "snapshot", service, instance,
                    Values.AggregateId(table, row), Convert.ToInt64(record[^1], CultureInfo.InvariantCulture),
                    Values.ToJson(table, row), correlationId, null, (string)record[0]!));
                count++;
            }
        }
        unit.Commit();
        return count;
    }
}
