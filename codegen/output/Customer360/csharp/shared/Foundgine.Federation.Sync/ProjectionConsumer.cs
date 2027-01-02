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
/// <summary>One model's rows of one subject, in the service that owns them.</summary>
public sealed record OwnerRequest(string Tenant, string Key, string Model, string Property, string Service);

/// <summary>How owners are called: over their database (Federation.Owners) or their API.</summary>
public interface IOwners
{
    /// <summary>The rows as they are now.</summary>
    List<OwnerRow> Current(OwnerRequest request);

    /// <summary>Publishes the rows to the owner's outbox; returns how many.</summary>
    int Publish(OwnerRequest request);
}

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

    private (Dictionary<string, object?> Values, List<string> Missing, bool AnyPart) ComputeValues(Unit unit, string tenant, string join) =>
        Compose(join, model => Sources(unit, tenant, model, join));

    /// <summary>The value rules, over rows from anywhere: the stored copy, or what the owners hold now.</summary>
    private (Dictionary<string, object?> Values, List<string> Missing, bool AnyPart) Compose(string join,
        Func<string, List<(JsonObject Data, bool Deleted)>> rowsOf)
    {
        var parts = new Dictionary<string, JsonObject?>(StringComparer.Ordinal);
        var missing = new List<string>();
        var anyPart = false;
        foreach (var part in composition["parts"].Objects())
        {
            var rows = rowsOf(part.Str("model"));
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
            foreach (var (data, _) in rowsOf(aggregate.Str("count")))
                if (where is null || (allowed!.Contains(Convert.ToString(Values.FromJson(data[where.Str("property")]), CultureInfo.InvariantCulture) ?? "")))
                    count++;
            // Zero rows from a domain that does not know the subject is unknown, not zero.
            var knownBy = (string?)aggregate["knownBy"];
            values[aggregate.Str("property")] = count == 0 && knownBy is not null && parts.GetValueOrDefault(knownBy) is null ? null : (object)count;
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
    /// <summary>The composite of one subject, checked against its owners. The answer is always built from the owners' rows,
    /// never from the stored copy; the <c>reconciliation</c> column says whether the stored copy agreed. A domain that cannot
    /// answer gives null, not the old value. Null: every domain answered and none has a row.</summary>
    public Dictionary<string, object?>? Reconcile(string tenant, string join, IOwners owners, DateTimeOffset? now = null) =>
        Reconcile(tenant, join, owners, now, []);

    /// <summary>One composite at the consistency the workflow declares. A caller can ask for stricter, never looser.</summary>
    public Dictionary<string, object?>? Read(string tenant, string join, string workflow, IOwners owners,
        bool requireVerified = false, DateTimeOffset? now = null)
    {
        var policy = composition["consistency"]![workflow] ?? throw new ArgumentException($"unknown workflow '{workflow}'");
        var cached = new HashSet<string>(StringComparer.Ordinal);
        foreach (var model in joinProperty.Keys)
        {
            var domain = (string)plan.Service(subscriptions[model].Str("from"))["domain"]!;
            var level = (string?)policy["domains"]![domain] ?? (string)policy["default"]!;
            if (!requireVerified && level == "cached") cached.Add(model);
        }
        return Reconcile(tenant, join, owners, now, cached);
    }

    /// <summary>Models in <paramref name="cached"/> are taken from the stored copy without calling their owner.</summary>
    private Dictionary<string, object?>? Reconcile(string tenant, string join, IOwners owners, DateTimeOffset? now, HashSet<string> cached)
    {
        var stored = joinProperty.Keys.ToDictionary(m => m, _ => new SortedDictionary<string, long>(StringComparer.Ordinal), StringComparer.Ordinal);
        var kept = cached.ToDictionary(m => m, _ => new List<(JsonObject Data, bool Deleted)>(), StringComparer.Ordinal);
        var updated = new Dictionary<string, DateTimeOffset>(StringComparer.Ordinal);
        using (var unit = new Unit(connection))
        {
            var a = new Args();
            foreach (var row in unit.Query($"SELECT model, aggregate_id, aggregate_version, CAST(data AS text), CAST(EXTRACT(EPOCH FROM updated_at) * 1000 AS bigint) FROM {sources} WHERE {tenantColumn} = {a.Add(tenant)} " +
                                           $"AND join_value = {a.Add(join)} AND NOT deleted ORDER BY model, aggregate_id", a))
            {
                var model = (string)row[0]!;
                if (stored.TryGetValue(model, out var versions))
                    versions[(string)row[1]!] = Convert.ToInt64(row[2], CultureInfo.InvariantCulture);
                if (!cached.Contains(model)) continue;
                kept[model].Add((JsonNode.Parse((string)row[3]!)!.AsObject(), false));
                var at = DateTimeOffset.FromUnixTimeMilliseconds(Convert.ToInt64(row[4], CultureInfo.InvariantCulture));
                if (!updated.TryGetValue(model, out var last) || at > last) updated[model] = at;
            }
            unit.Commit();
        }
        // No transaction is open while the owners are called.
        var live = new Dictionary<string, List<(JsonObject Data, bool Deleted)>>(StringComparer.Ordinal);
        var domains = new List<Dictionary<string, object?>>();
        var unreachable = new HashSet<string>(StringComparer.Ordinal);
        var stale = new List<string>();
        foreach (var model in joinProperty.Keys)
        {
            var request = Request(tenant, join, model);
            var entry = new Dictionary<string, object?> { ["model"] = model, ["service"] = request.Service, ["stored"] = stored[model] };
            if (cached.Contains(model))
            {
                live[model] = kept[model];
                (entry["status"], entry["live"]) = ("cached", null);
                entry["updatedAt"] = updated.TryGetValue(model, out var at) ? at.ToString("O", CultureInfo.InvariantCulture) : null;
                domains.Add(entry);
                continue;
            }
            try
            {
                var rows = owners.Current(request);
                var versions = new SortedDictionary<string, long>(rows.ToDictionary(r => r.AggregateId, r => r.Version), StringComparer.Ordinal);
                live[model] = rows.Select(r => (r.Data, false)).ToList();
                var same = versions.SequenceEqual(stored[model]);
                (entry["live"], entry["status"]) = (versions, same ? "current" : "stale");
                if (!same) stale.Add(model);
            }
            catch (Exception e)
            {
                live[model] = [];
                unreachable.Add(model);
                (entry["live"], entry["status"], entry["error"]) = (null, "unreachable", e.Message);
            }
            domains.Add(entry);
        }
        var (values, missing, _) = Compose(join, m => live[m]);
        if (unreachable.Count == 0 && live.Values.All(r => r.Count == 0) && stored.Values.All(v => v.Count == 0)) return null;
        // A count that could not be read is unknown, even when the domain's other model answered.
        foreach (var aggregate in composition["aggregates"].Objects())
            if (unreachable.Contains(aggregate.Str("count")) || (string?)aggregate["knownBy"] is { } knownBy && unreachable.Contains(knownBy))
                values[aggregate.Str("property")] = null;
        if (stale.Count > 0) RequestRepublish(tenant, join, stale, owners, now);
        else if (unreachable.Count == 0 && cached.Count == 0 && missing.Count == 0 && !values.ContainsValue(null))
            ForgetBackoff(tenant, join, now);
        var record = new Dictionary<string, object?> { [plan.TenantColumn] = tenant };
        foreach (var (property, value) in values) record[columns[property].Str("column")] = value;
        record["sync_status"] = missing.Count == 0 ? "complete" : "incomplete";
        record["reconciliation"] = new Dictionary<string, object?>
        {
            ["status"] = unreachable.Count > 0 ? "unverified" : stale.Count > 0 ? "refreshed" : cached.Count > 0 ? "cached" : "current",
            ["checkedAt"] = (now ?? DateTimeOffset.UtcNow).ToString("O", CultureInfo.InvariantCulture),
            ["domains"] = domains,
        };
        return record;
    }

    private OwnerRequest Request(string tenant, string join, string model) =>
        new(tenant, join, model, joinProperty[model], subscriptions[model].Str("from"));

    /// <summary>Lets the stored copy catch up through the owner's outbox, at most once per backoff period.</summary>
    private void RequestRepublish(string tenant, string join, List<string> models, IOwners owners, DateTimeOffset? now)
    {
        using (var unit = new Unit(connection))
        {
            var claimed = Claim(unit, tenant, join, Time(unit, now));
            unit.Commit();
            if (!claimed) return;
        }
        foreach (var model in models)
        {
            try { owners.Publish(Request(tenant, join, model)); }
            catch (Exception e) // the answer is already right; the next claim tries again
            {
                System.Diagnostics.Trace.TraceWarning($"republish of {model} {tenant}/{join} failed: {e.Message}");
            }
        }
    }

    /// <summary>A subject that matches its owners, and whose wait is over, starts from the shortest wait the next time.</summary>
    private void ForgetBackoff(string tenant, string join, DateTimeOffset? now)
    {
        using var unit = new Unit(connection);
        var at = Time(unit, now);
        var a = new Args();
        unit.Exec($"DELETE FROM {RepairsTable} WHERE {tenantColumn} = {a.Add(tenant)} AND join_value = {a.Add(join)} " +
                  $"AND next_at <= CAST({a.Add(at)} AS timestamptz)", a);
        unit.Commit();
    }

    private string RepairsTable => Sql.Q(service.Str("schema"), composition["repair"]!.AsObject().Str("table"));

    private static string Time(Unit unit, DateTimeOffset? now)
    {
        var a = new Args();
        return (string)unit.One($"SELECT CAST(COALESCE(CAST({a.Add(now?.UtcDateTime.ToString("O", CultureInfo.InvariantCulture))} AS timestamptz), now()) AS text)", a)![0]!;
    }

    private bool Claim(Unit unit, string tenant, string join, string at)
    {
        var retry = composition["repair"]!["retryAfterMs"]!.GetValue<long>();
        var longest = composition["repair"]!["maxRetryAfterMs"]!.GetValue<long>();
        var a = new Args();
        var sql = $"INSERT INTO {RepairsTable} AS r ({tenantColumn}, join_value, attempts, next_at) VALUES ({a.Add(tenant)}, {a.Add(join)}, 1, " +
                  $"CAST({a.Add(at)} AS timestamptz) + {a.Add(retry)} * interval '1 millisecond') " +
                  $"ON CONFLICT ({tenantColumn}, join_value) DO UPDATE SET attempts = r.attempts + 1, next_at = CAST({a.Add(at)} AS timestamptz) + " +
                  $"LEAST({a.Add(retry)} * power(2, LEAST(r.attempts, 20)), {a.Add(longest)}) * interval '1 millisecond' " +
                  $"WHERE r.next_at <= CAST({a.Add(at)} AS timestamptz) RETURNING attempts";
        return unit.One(sql, a) is not null;
    }

    /// <summary>The rows to ask owners for again: for each due subject, every model it has never received a row of (a deleted
    /// row counts as received). Claiming starts the subject's backoff, so each request is made once.</summary>
    public List<OwnerRequest> ClaimRepairs(DateTimeOffset? now = null)
    {
        var batch = composition["repair"]!["batchSize"]!.GetValue<int>();
        var repairs = RepairsTable;
        var unfilled = string.Join(" OR ", columns.Where(c => c.Key != key).Select(c => $"{Sql.Q(c.Value.Str("column"))} IS NULL")
            .Prepend("sync_status = 'incomplete'"));
        var requests = new List<OwnerRequest>();
        using var unit = new Unit(connection);
        var at = Time(unit, now);
        var subjects = unit.Query($"SELECT {tenantColumn}, {Sql.Q(columns[key].Str("column"))} FROM {targetTable} WHERE {unfilled} " +
                                  $"UNION SELECT {tenantColumn}, join_value FROM {pending} ORDER BY 1, 2", new Args());
        var wanted = new List<((string Tenant, string Join) Subject, List<string> Models)>();
        foreach (var subject in subjects)
        {
            var (tenant, join) = ((string)subject[0]!, (string)subject[1]!);
            var missing = composition["parts"].Objects().Select(p => p.Str("model"))
                .Where(m => Sources(unit, tenant, m, join, includeDeleted: true).Count == 0).ToList();
            foreach (var aggregate in composition["aggregates"].Objects())
                if ((string?)aggregate["knownBy"] is { } knownBy && missing.Contains(knownBy)) missing.Add(aggregate.Str("count"));
            if (missing.Count > 0) wanted.Add(((tenant, join), missing));
        }
        // A subject that needs nothing, and whose wait is over, starts from the shortest wait the next time.
        var open = wanted.Select(w => w.Subject).ToHashSet();
        var due = new Args();
        foreach (var row in unit.Query($"SELECT {tenantColumn}, join_value FROM {repairs} WHERE next_at <= CAST({due.Add(at)} AS timestamptz)", due))
        {
            if (open.Contains(((string)row[0]!, (string)row[1]!))) continue;
            var d = new Args();
            unit.Exec($"DELETE FROM {repairs} WHERE {tenantColumn} = {d.Add((string)row[0]!)} AND join_value = {d.Add((string)row[1]!)}", d);
        }
        var claimed = 0;
        foreach (var ((tenant, join), models) in wanted)
        {
            if (claimed >= batch) break;
            if (!Claim(unit, tenant, join, at)) continue;
            claimed++;
            requests.AddRange(models.Select(m => Request(tenant, join, m)));
        }
        unit.Commit();
        return requests;
    }

    public void Reset()
    {
        using var unit = new Unit(connection);
        foreach (var table in new[] { targetTable, sources, pending, inbox, RepairsTable }) unit.Exec($"DELETE FROM {table}");
        unit.Commit();
    }
}
