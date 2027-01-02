// UNCOMPILED: written without a .NET SDK in the sandbox. Port of src/federation/python/foundgine_federation_sync/store.py; mutation support (Insert, Remove, tombstone versions) ported from the Java OwnerStore.
using System.Data.Common;
using System.Globalization;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Owner-side persistence: the entity change and its outbox event commit in one database transaction. Every write names its tenant;
/// rows are keyed by (tenant, business key) and there is no default tenant on this path.
/// </summary>
/// <summary>One row of an owner as it is now.</summary>
public sealed record OwnerRow(string AggregateId, long Version, JsonObject Data);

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

    /// <summary>Quoted tombstone table, or null when the service takes part in no mutation.</summary>
    private string? Versions() =>
        service["mutationLedger"] is JsonObject ledger ? Sql.Q(service.Str("schema"), ledger.Str("versions")) : null;

    /// <summary>Version of a new row: above the last delete of the same key, so projections do not drop it as stale.</summary>
    private long NextVersion(Unit unit, JsonObject table, string tenant, IReadOnlyDictionary<string, object?> row)
    {
        var versions = Versions();
        if (versions is null) return 1;
        var args = new Args();
        var last = unit.One($"SELECT row_version FROM {versions} WHERE {Sql.Q(plan.TenantColumn)} = {args.Add(tenant)} " +
                            $"AND model = {args.Add(table.Str("model"))} AND aggregate_id = {args.Add(Values.AggregateId(table, row))} FOR UPDATE", args);
        return last is null ? 1 : Convert.ToInt64(last[0], CultureInfo.InvariantCulture) + 1;
    }

    private void Tombstone(Unit unit, JsonObject table, string tenant, IReadOnlyDictionary<string, object?> row, long version)
    {
        var versions = Versions();
        if (versions is null) return;
        var args = new Args();
        unit.Exec($"INSERT INTO {versions} ({Sql.Q(plan.TenantColumn)}, model, aggregate_id, row_version) VALUES (" +
                  $"{args.Add(tenant)}, {args.Add(table.Str("model"))}, {args.Add(Values.AggregateId(table, row))}, {args.Add(version)}) " +
                  $"ON CONFLICT ({Sql.Q(plan.TenantColumn)}, model, aggregate_id) DO UPDATE SET row_version = EXCLUDED.row_version", args);
    }

    private void InsertRow(Unit unit, JsonObject table, string tenant, IReadOnlyDictionary<string, object?> row, long version)
    {
        var args = new Args();
        var names = new List<string> { Sql.Q(plan.TenantColumn) };
        var placeholders = new List<string> { args.Add(tenant) };
        foreach (var c in table["columns"].Objects()) { names.Add(Sql.Q(c.Str("column"))); placeholders.Add(Values.Bind(args, c, row[c.Str("property")])); }
        names.Add("row_version");
        placeholders.Add(args.Add(version));
        unit.Exec($"INSERT INTO {Sql.Q(table.Str("schema"), table.Str("table"))} ({string.Join(", ", names)}) VALUES ({string.Join(", ", placeholders)})", args);
    }

    /// <summary>Deletes the row, records the tombstone and appends the <c>deleted</c> event (last state, version above the last write).</summary>
    private JsonObject DeleteRow(Unit unit, JsonObject table, string tenant, IReadOnlyList<object?> keyValues,
        IReadOnlyDictionary<string, object?> row, long version, string? correlationId)
    {
        var args = new Args();
        unit.Exec($"DELETE FROM {Sql.Q(table.Str("schema"), table.Str("table"))} WHERE {KeyFilter(table, args, tenant, keyValues)}", args);
        Tombstone(unit, table, tenant, row, version + 1);
        var evt = Envelope.Build(table.Str("model"), "deleted", service, instance, Values.AggregateId(table, row),
            version + 1, Values.ToJson(table, row), correlationId, null, tenant);
        WriteOutbox(unit, plan, service, evt);
        return evt;
    }

    /// <summary>Create-only write inside the caller's transaction; null when the key exists. Returns the outbox event.</summary>
    internal JsonObject? Insert(Unit unit, JsonObject table, IReadOnlyDictionary<string, object?> data, string? correlationId, string tenant)
    {
        var row = Row(table, data);
        if (Select(unit, table, tenant, table["key"].Strings().Select(k => row[k]).ToList()) is not null) return null;
        var version = NextVersion(unit, table, tenant, row);
        InsertRow(unit, table, tenant, row, version);
        var evt = Envelope.Build(table.Str("model"), "upserted", service, instance, Values.AggregateId(table, row), version,
            Values.ToJson(table, row), correlationId, null, tenant);
        WriteOutbox(unit, plan, service, evt);
        return evt;
    }

    /// <summary>
    /// Deletes a row inside the caller's transaction, only while it is still at <paramref name="expectedVersion"/> (-1: any).
    /// False when the row is already gone.
    /// </summary>
    internal bool Remove(Unit unit, JsonObject table, IReadOnlyDictionary<string, object?> key, long expectedVersion, string? correlationId, string tenant)
    {
        var columns = table["columns"].Objects().ToList();
        var keyValues = table["key"].Strings()
            .Select(k => Values.Normalize(columns.First(c => c.Str("property") == k), key.GetValueOrDefault(k))).ToList();
        var current = Select(unit, table, tenant, keyValues);
        if (current is null) return false;
        if (expectedVersion >= 0 && current.Value.Version != expectedVersion)
            throw new MutationStore.Conflict($"{table.Str("model")} was changed after this mutation wrote it; it is not deleted");
        DeleteRow(unit, table, tenant, keyValues, current.Value.Row, current.Value.Version, correlationId);
        return true;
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
            version = NextVersion(unit, table, tenant, row);
            InsertRow(unit, table, tenant, row, version);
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
        var evt = DeleteRow(unit, table, tenant, keyValues, current.Value.Row, current.Value.Version, correlationId);
        unit.Commit();
        return evt;
    }


    /// <summary>Initial load / reconciliation: one <c>snapshot</c> event per current row, at the row's current version.</summary>
    public int Snapshot(string? model = null, string? correlationId = null, string? tenant = null,
        (string Property, string Value)? where = null)
    {
        if (tenant is not null) tenant = Tenancy.Check(tenant);
        // A key is unique only inside a tenant, and only a named model is known to have the property.
        if (where is not null && (model is null || tenant is null))
            throw new ArgumentException("a snapshot of one subject needs a model and a tenant");
        var tables = model is not null ? [plan.Table(plan.ModelId(service, model))] : service["tables"].Objects().ToList();
        var count = 0;
        using var unit = new Unit(connection);
        foreach (var table in tables)
        {
            foreach (var (owner, id, version, data) in Rows(unit, table, tenant, where))
            {
                WriteOutbox(unit, plan, service, Envelope.Build(table.Str("model"), "snapshot", service, instance,
                    id, version, data, correlationId, null, owner));
                count++;
            }
        }
        unit.Commit();
        return count;
    }

    /// <summary>The rows of one subject as they are now. Writes nothing.</summary>
    public List<OwnerRow> Current(string model, string tenant, (string Property, string Value) where)
    {
        var table = plan.Table(plan.ModelId(service, model));
        using var unit = new Unit(connection);
        var rows = Rows(unit, table, Tenancy.Check(tenant), where).Select(r => new OwnerRow(r.Id, r.Version, r.Data)).ToList();
        unit.Commit();
        return rows;
    }

    private IEnumerable<(string Tenant, string Id, long Version, JsonObject Data)> Rows(Unit unit, JsonObject table, string? tenant,
        (string Property, string Value)? where)
    {
        var columns = table["columns"].Objects().ToList();
        var args = new Args();
        var order = string.Join(", ", new[] { plan.TenantColumn }.Concat(table["keyColumns"].Strings()).Select(Sql.Q));
        var sql = $"SELECT {Sql.Q(plan.TenantColumn)}, {string.Join(", ", columns.Select(Values.ReadExpression))}, row_version " +
                  $"FROM {Sql.Q(table.Str("schema"), table.Str("table"))}";
        var filters = new List<string>();
        if (tenant is not null) filters.Add($"{Sql.Q(plan.TenantColumn)} = {args.Add(tenant)}");
        if (where is { } only)
        {
            var column = columns.FirstOrDefault(c => c.Str("property") == only.Property)
                ?? throw new ArgumentException($"{table.Str("model")} has no property '{only.Property}'");
            filters.Add($"{Sql.Q(column.Str("column"))} = {Values.Bind(args, column, only.Value)}");
        }
        if (filters.Count > 0) sql += " WHERE " + string.Join(" AND ", filters);
        foreach (var record in unit.Query(sql + " ORDER BY " + order, args))
        {
            var row = columns.Select((c, i) => (c.Str("property"), Values.FromDb(c, record[i + 1]))).ToDictionary(p => p.Item1, p => p.Item2);
            yield return ((string)record[0]!, Values.AggregateId(table, row), Convert.ToInt64(record[^1], CultureInfo.InvariantCulture),
                Values.ToJson(table, row));
        }
    }
}
