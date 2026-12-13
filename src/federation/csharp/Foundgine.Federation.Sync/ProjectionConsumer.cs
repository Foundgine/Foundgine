// UNCOMPILED: written without a .NET SDK in the sandbox. Port of src/federation/python/foundgine_federation_sync/projection.py.
using System.Data.Common;
using System.Globalization;
using System.Text;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Composite projection consumer (the composition service): transport events + inbox -> locally persisted composite rows. Per message, in
/// ONE database transaction: inbox insert (idempotency) -> origin/ownership checks -> versioned source-state upsert -> recomputation
/// of the affected composites -> the composite's own outbox event. The offset is committed only after that transaction commits.
/// Every event belongs to exactly one tenant; nothing is joined, counted or deleted across tenants.
/// </summary>
public sealed class ProjectionConsumer
{
    private readonly SyncPlan plan;
    private readonly JsonObject service;
    private readonly DbConnection connection;
    private readonly ITransport transport;
    private readonly string instance;
    private readonly JsonObject composition;
    private readonly JsonObject target;
    private readonly string inbox, sources, pending, targetTable, tenantColumn;
    private readonly Dictionary<string, JsonObject> subscriptions;
    private readonly Dictionary<string, string> topicOwner, joinProperty;
    private readonly Dictionary<string, JsonObject> columns;
    private readonly string key;
    private readonly bool deletionPropagation;
    private readonly long timeoutMs;
    private readonly int maxAttempts;

    public string Group { get; }
    public IReadOnlyList<string> Topics { get; }
    public Dictionary<string, int> Stats { get; } = new(StringComparer.Ordinal);

    public ProjectionConsumer(SyncPlan plan, string serviceId, DbConnection connection, ITransport transport, string instance)
    {
        (this.plan, this.connection, this.transport, this.instance) = (plan, connection, transport, instance);
        service = plan.Service(serviceId);
        if (service["composition"] is not JsonObject comp || service["inbox"] is not JsonObject inboxNode)
            throw new ArgumentException($"service '{serviceId}' declares no composition with an inbox");
        composition = comp;
        var schema = service.Str("schema");
        target = plan.Table(composition.Str("model"));
        inbox = Sql.Q(schema, inboxNode.Str("table"));
        sources = Sql.Q(schema, composition.Str("sourcesTable"));
        pending = Sql.Q(schema, composition.Str("pendingTable"));
        targetTable = Sql.Q(schema, target.Str("table"));
        tenantColumn = Sql.Q(plan.TenantColumn);
        var subs = service["subscriptions"].Objects().ToList();
        subscriptions = subs.ToDictionary(s => s.Str("model"), s => s, StringComparer.Ordinal);
        Topics = subs.Select(s => s.Str("topic")).Distinct().Order(StringComparer.Ordinal).ToList();
        Group = subs[0].Str("consumerGroup");
        topicOwner = subs.GroupBy(s => s.Str("topic")).ToDictionary(g => g.Key, g => g.Last().Str("from"), StringComparer.Ordinal);
        joinProperty = composition["parts"].Objects().ToDictionary(p => p.Str("model"), p => p.Str("joinProperty"), StringComparer.Ordinal);
        foreach (var a in composition["aggregates"].Objects()) joinProperty[a.Str("count")] = a.Str("joinProperty");
        maxAttempts = plan.MaxAttempts;
        columns = target["columns"].Objects().ToDictionary(c => c.Str("property"), c => c, StringComparer.Ordinal);
        key = composition.Str("key");
        deletionPropagation = composition["deletionPropagation"]!.GetValue<bool>();
        timeoutMs = composition["completeness"]!["timeoutMs"]!.GetValue<long>();
    }

    // ---------------------------------------------------------------------------------------------------------- consume

    /// <summary>Processes messages until <paramref name="idlePolls"/> consecutive empty polls (or maxMessages); returns the messages handled.</summary>
    public int Run(ITransportConsumer? consumer = null, int? maxMessages = null, int idlePolls = 1, TimeSpan pollTimeout = default)
    {
        var own = consumer is null;
        consumer ??= transport.Consumer(Group, Topics);
        int handled = 0, idle = 0;
        try
        {
            while (maxMessages is null || handled < maxMessages)
            {
                var message = consumer.Poll(pollTimeout);
                if (message is null)
                {
                    if (++idle >= idlePolls) break;
                    continue;
                }
                idle = 0;
                Handle(message);
                consumer.Commit(message); // only after the database transaction committed
                handled++;
            }
        }
        finally { if (own) consumer.Dispose(); }
        return handled;
    }

    public string Handle(Message message)
    {
        ParsedEvent evt;
        try { evt = Envelope.Parse(message.Value); }
        catch (InvalidEventException error) { return DeadLetter(message, error.Message, null); }
        Exception? last = null;
        for (var attempt = 1; attempt <= maxAttempts; attempt++)
        {
            try
            {
                var outcome = Apply(message, evt);
                Count(outcome);
                return outcome;
            }
            catch (Exception error) { last = error; } // transient or persistent: retried, then dead-lettered
        }
        return DeadLetter(message, last!.ToString(), evt);
    }

    private void Count(string outcome) => Stats[outcome] = Stats.GetValueOrDefault(outcome) + 1;

    private string DeadLetter(Message message, string reason, ParsedEvent? evt)
    {
        var body = new JsonObject
        {
            ["deadLetter"] = new JsonObject
            {
                ["reason"] = reason, ["topic"] = message.Topic, ["partition"] = message.Partition, ["offset"] = message.Offset,
            },
            ["value"] = Encoding.UTF8.GetString(message.Value),
        };
        transport.Publish(plan.DeadLetterTopic(message.Topic), message.Key, Encoding.UTF8.GetBytes(Sorted(body).ToJsonString()));
        transport.Flush();
        if (evt is not null)
        {
            using var unit = new Unit(connection);
            Inbox(unit, evt, message, "dead-lettered");
            unit.Commit();
        }
        Count("dead-lettered");
        return "dead-lettered";
    }

    private static JsonObject Sorted(JsonObject o) => new(o.OrderBy(p => p.Key, StringComparer.Ordinal)
        .Select(p => KeyValuePair.Create(p.Key, p.Value is JsonObject c ? Sorted(c) : p.Value?.DeepClone())));

    private bool Inbox(Unit unit, ParsedEvent evt, Message message, string outcome)
    {
        var a = new Args();
        var sql = $"INSERT INTO {inbox} (event_id, {tenantColumn}, model, aggregate_id, aggregate_version, origin_service, origin_instance, topic, " +
                  $"kafka_partition, kafka_offset, outcome) VALUES ({a.Add(evt.Id.ToString(), "uuid")}, {a.Add(evt.Tenant)}, {a.Add(evt.Model)}, " +
                  $"{a.Add(evt.AggregateId)}, {a.Add(evt.Version)}, {a.Add(evt.OriginService)}, {a.Add(evt.OriginInstance)}, {a.Add(message.Topic)}, " +
                  $"{a.Add((long)message.Partition)}, {a.Add(message.Offset)}, {a.Add(outcome)}) ON CONFLICT (event_id) DO NOTHING";
        return unit.Exec(sql, a) == 1;
    }

    private string Apply(Message message, ParsedEvent evt)
    {
        using var unit = new Unit(connection);
        string? outcome;
        if (evt.OriginService == service.Str("id")) outcome = "own-origin";
        else if (!topicOwner.TryGetValue(message.Topic, out var owner) || owner != evt.OriginService
                 || (subscriptions.TryGetValue(evt.Model, out var sub) && sub.Str("from") != evt.OriginService))
            outcome = "rejected"; // forged origin: not the topic's owner or not the model's owner
        else if (!subscriptions.ContainsKey(evt.Model)) outcome = "ignored"; // published by the owner, but not subscribed
        else outcome = null;
        if (!Inbox(unit, evt, message, outcome ?? "applied")) return "duplicate"; // dispose rolls back; nothing was written
        if (outcome is not null)
        {
            unit.Commit();
            return outcome;
        }
        outcome = ApplySource(unit, evt);
        if (outcome != "applied")
        {
            var a = new Args();
            unit.Exec($"UPDATE {inbox} SET outcome = {a.Add(outcome)} WHERE event_id = {a.Add(evt.Id.ToString(), "uuid")}", a);
        }
        unit.Commit();
        return outcome;
    }

    // ------------------------------------------------------------------------------------------------------ source state

    private string ApplySource(Unit unit, ParsedEvent evt)
    {
        var a = new Args();
        var current = unit.One($"SELECT aggregate_version, join_value FROM {sources} WHERE {tenantColumn} = {a.Add(evt.Tenant)} " +
                               $"AND model = {a.Add(evt.Model)} AND aggregate_id = {a.Add(evt.AggregateId)} FOR UPDATE", a);
        if (current is not null)
        {
            var stored = Convert.ToInt64(current[0], CultureInfo.InvariantCulture);
            if (evt.Version <= stored) return evt.Kind == "snapshot" && evt.Version == stored ? "unchanged" : "stale";
        }
        string? join = evt.Data[joinProperty[evt.Model]] is JsonNode j ? Convert.ToString(Values.FromJson(j), CultureInfo.InvariantCulture) : null;
        var b = new Args();
        unit.Exec($"INSERT INTO {sources} ({tenantColumn}, model, aggregate_id, aggregate_version, join_value, data, deleted) VALUES " +
                  $"({b.Add(evt.Tenant)}, {b.Add(evt.Model)}, {b.Add(evt.AggregateId)}, {b.Add(evt.Version)}, {b.Add(join)}, " +
                  $"{b.Add(evt.Data.ToJsonString(), "jsonb")}, {b.Add(evt.Kind == "deleted")}) " +
                  $"ON CONFLICT ({tenantColumn}, model, aggregate_id) DO UPDATE SET aggregate_version = EXCLUDED.aggregate_version, " +
                  "join_value = EXCLUDED.join_value, data = EXCLUDED.data, deleted = EXCLUDED.deleted, updated_at = now()", b);
        var affected = new HashSet<string>(StringComparer.Ordinal);
        if (join is not null) affected.Add(join);
        if (current?[1] is string previous) affected.Add(previous);
        foreach (var value in affected) Recompute(unit, evt.Tenant, value, evt);
        return "applied";
    }

    // -------------------------------------------------------------------------------------------------------- composite

    private List<(JsonObject Data, bool Deleted)> Sources(Unit unit, string tenant, string model, string join, bool includeDeleted = false)
    {
        var a = new Args();
        var sql = $"SELECT CAST(data AS text), deleted FROM {sources} WHERE {tenantColumn} = {a.Add(tenant)} AND model = {a.Add(model)} " +
                  $"AND join_value = {a.Add(join)}" + (includeDeleted ? "" : " AND NOT deleted") + " ORDER BY aggregate_id";
        return unit.Query(sql, a).Select(r => (JsonNode.Parse((string)r[0]!)!.AsObject(), (bool)r[1]!)).ToList();
    }

    private (Dictionary<string, object?> Values, List<string> Missing, bool AnyPart) ComputeValues(Unit unit, string tenant, string join)
    {
        var parts = new Dictionary<string, JsonObject?>(StringComparer.Ordinal);
        var missing = new List<string>();
        var anyPart = false;
        foreach (var part in composition["parts"].Objects())
        {
            var rows = Sources(unit, tenant, part.Str("model"), join);
            parts[part.Str("model")] = rows.Count > 0 ? rows[0].Data : null;
            anyPart |= rows.Count > 0;
            if (part["required"]!.GetValue<bool>() && rows.Count == 0) missing.Add(part.Str("model"));
        }
        var values = new Dictionary<string, object?>(StringComparer.Ordinal) { [key] = join };
        foreach (var copy in composition["copies"].Objects())
        {
            var source = parts.GetValueOrDefault(copy.Str("from"));
            values[copy.Str("property")] = source is null ? null : Values.FromJson(source[copy.Str("property")]);
        }
        foreach (var aggregate in composition["aggregates"].Objects())
        {
            var where = aggregate["where"] as JsonObject;
            var allowed = where?["in"].Strings().ToHashSet(StringComparer.Ordinal);
            long count = 0;
            foreach (var (data, _) in Sources(unit, tenant, aggregate.Str("count"), join))
                if (where is null || (allowed!.Contains(Convert.ToString(Values.FromJson(data[where.Str("property")]), CultureInfo.InvariantCulture) ?? "")))
                    count++;
            values[aggregate.Str("property")] = count;
        }
        return (values, missing, anyPart);
    }

    private (Dictionary<string, object?> Values, long Version, string Status)? Current(Unit unit, string tenant, string join)
    {
        var props = columns.Keys.ToList();
        var a = new Args();
        var keyColumn = columns[key];
        var row = unit.One($"SELECT {string.Join(", ", props.Select(p => Values.ReadExpression(columns[p])))}, row_version, sync_status FROM {targetTable} " +
                           $"WHERE {tenantColumn} = {a.Add(tenant)} AND {Sql.Q(keyColumn.Str("column"))} = {Values.Bind(a, keyColumn, join)} FOR UPDATE", a);
        if (row is null) return null;
        var values = props.Select((p, i) => (p, Values.FromDb(columns[p], row[i]))).ToDictionary(x => x.p, x => x.Item2, StringComparer.Ordinal);
        return (values, Convert.ToInt64(row[^2], CultureInfo.InvariantCulture), (string)row[^1]!);
    }

    private void ClearPending(Unit unit, string tenant, string join)
    {
        var a = new Args();
        unit.Exec($"DELETE FROM {pending} WHERE {tenantColumn} = {a.Add(tenant)} AND join_value = {a.Add(join)}", a);
    }

    /// <summary>Recomputes the composite of (tenant, join) from that tenant's source state only.</summary>
    public string Recompute(Unit unit, string tenant, string join, ParsedEvent? cause = null, bool forceIncomplete = false)
    {
        var (values, missing, anyPart) = ComputeValues(unit, tenant, join);
        var current = Current(unit, tenant, join);
        var keyColumn = columns[key];
        if (missing.Count > 0 && !forceIncomplete)
        {
            var tombstoned = missing.Where(m => Sources(unit, tenant, m, join, includeDeleted: true).Count > 0).ToList();
            if (current is null)
            {
                // any aggregate (OpenTickets) with a non-zero count also starts a wait, as in the Python consumer
                var hasAggregate = composition["aggregates"].Objects().Any(ag => values.GetValueOrDefault(ag.Str("property")) is long n && n > 0);
                if ((anyPart || hasAggregate) && !(deletionPropagation && tombstoned.Count > 0))
                {
                    var p = new Args();
                    unit.Exec($"INSERT INTO {pending} ({tenantColumn}, join_value) VALUES ({p.Add(tenant)}, {p.Add(join)}) ON CONFLICT DO NOTHING", p);
                    return "pending";
                }
                ClearPending(unit, tenant, join);
                return "absent";
            }
            if (deletionPropagation && tombstoned.Count > 0)
            {
                var d = new Args();
                unit.Exec($"DELETE FROM {targetTable} WHERE {tenantColumn} = {d.Add(tenant)} AND {Sql.Q(keyColumn.Str("column"))} = {Values.Bind(d, keyColumn, join)}", d);
                Emit(unit, tenant, "deleted", current.Value.Values, current.Value.Version + 1, cause);
                return "deleted";
            }
        }
        var status = missing.Count > 0 ? "incomplete" : "complete";
        var props = columns.Keys.ToList();
        var normalized = props.ToDictionary(p => p, p => Values.Normalize(columns[p], values.GetValueOrDefault(p)), StringComparer.Ordinal);
        long version;
        if (current is null)
        {
            var a = new Args();
            var names = new List<string> { tenantColumn };
            var placeholders = new List<string> { a.Add(tenant) };
            foreach (var prop in props) { names.Add(Sql.Q(columns[prop].Str("column"))); placeholders.Add(Values.Bind(a, columns[prop], normalized[prop])); }
            unit.Exec($"INSERT INTO {targetTable} ({string.Join(", ", names)}, sync_status) VALUES ({string.Join(", ", placeholders)}, {a.Add(status)})", a);
            version = 1;
        }
        else
        {
            if (Values.Same(current.Value.Values, normalized) && current.Value.Status == status)
            {
                ClearPending(unit, tenant, join);
                return "unchanged";
            }
            var a = new Args();
            var others = props.Where(p => p != key).ToList();
            var sets = others.Select(p => $"{Sql.Q(columns[p].Str("column"))} = {Values.Bind(a, columns[p], normalized[p])}");
            var sql = $"UPDATE {targetTable} SET {string.Join(", ", sets)}, sync_status = {a.Add(status)}, row_version = row_version + 1, updated_at = now() " +
                      $"WHERE {tenantColumn} = {a.Add(tenant)} AND {Sql.Q(keyColumn.Str("column"))} = {Values.Bind(a, keyColumn, join)} RETURNING row_version";
            version = Convert.ToInt64(unit.One(sql, a)![0], CultureInfo.InvariantCulture);
        }
        if (status == "complete") ClearPending(unit, tenant, join);
        Emit(unit, tenant, "upserted", normalized, version, cause);
        return status;
    }

    private void Emit(Unit unit, string tenant, string kind, IReadOnlyDictionary<string, object?> values, long version, ParsedEvent? cause)
    {
        var data = new JsonObject();
        foreach (var column in target["columns"].Objects()) data[column.Str("property")] = Values.ToJson(values.GetValueOrDefault(column.Str("property")));
        OwnerStore.WriteOutbox(unit, plan, service, Envelope.Build(composition.Str("model"), kind, service, instance,
            Convert.ToString(values[key], CultureInfo.InvariantCulture)!, version, data, cause?.CorrelationId, cause?.Id.ToString(), tenant));
    }

    // ------------------------------------------------------------------------------------------------------ maintenance

    /// <summary>Writes composites that waited longer than completeness.timeout as <c>incomplete</c> (onTimeout: mark-incomplete).</summary>
    public List<string> CheckCompleteness(DateTimeOffset? now = null)
    {
        var written = new List<string>();
        if (composition["completeness"]!.Str("onTimeout") != "mark-incomplete") return written;
        using var unit = new Unit(connection);
        var a = new Args();
        var cutoff = now is null ? $"now() - ({a.Add(timeoutMs)} * interval '1 millisecond')"
            : $"{a.Add(now.Value.UtcDateTime.ToString("O", CultureInfo.InvariantCulture), "timestamptz")} - ({a.Add(timeoutMs)} * interval '1 millisecond')";
        var due = unit.Query($"SELECT {tenantColumn}, join_value FROM {pending} WHERE first_seen_at <= {cutoff} " +
                             $"ORDER BY {tenantColumn}, join_value FOR UPDATE SKIP LOCKED", a);
        foreach (var row in due)
        {
            var (tenant, join) = ((string)row[0]!, (string)row[1]!);
            if (Recompute(unit, tenant, join, forceIncomplete: true) is "incomplete" or "complete") written.Add(join);
            ClearPending(unit, tenant, join);
        }
        unit.Commit();
        return written;
    }

    /// <summary>Recomputes every composite from the stored source state (after a code fix or a lost projection table).</summary>
    public int Rebuild()
    {
        using var unit = new Unit(connection);
        var rows = unit.Query($"SELECT DISTINCT {tenantColumn}, join_value FROM {sources} WHERE join_value IS NOT NULL UNION " +
                              $"SELECT {tenantColumn}, {Sql.Q(columns[key].Str("column"))} FROM {targetTable} ORDER BY 1, 2");
        foreach (var row in rows) Recompute(unit, (string)row[0]!, (string)row[1]!);
        unit.Commit();
        return rows.Count;
    }

    /// <summary>Clears the projection, its source state, pending and inbox (a full replay from the topics follows).</summary>
    public void Reset()
    {
        using var unit = new Unit(connection);
        foreach (var table in new[] { targetTable, sources, pending, inbox }) unit.Exec($"DELETE FROM {table}");
        unit.Commit();
    }
}
