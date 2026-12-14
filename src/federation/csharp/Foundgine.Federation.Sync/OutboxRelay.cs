// UNCOMPILED: written without a .NET SDK in the sandbox. Port of relay.py.
using System.Data.Common;
using System.Text;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Outbox poller: relays unpublished outbox rows to the service's events topic (at-least-once). Rows are locked with SKIP LOCKED,
/// published, flushed and only then marked published in the same transaction. The production alternative is the generated Debezium
/// outbox connector; never run both against one database.
/// </summary>
public sealed class OutboxRelay
{
    private readonly SyncPlan plan;
    private readonly DbConnection connection;
    private readonly ITransport transport;
    private readonly string table;

    public OutboxRelay(SyncPlan plan, string serviceId, DbConnection connection, ITransport transport)
    {
        var service = plan.Service(serviceId);
        if (service["outbox"] is not JsonObject outbox) throw new ArgumentException($"service '{serviceId}' publishes no events");
        (this.plan, this.connection, this.transport) = (plan, connection, transport);
        table = Sql.Q(service.Str("schema"), outbox.Str("table"));
    }

    public int PublishPending(int? limit = null)
    {
        using var unit = new Unit(connection);
        var args = new Args();
        var rows = unit.Query($"SELECT id, event_key, topic, CAST(payload AS text) FROM {table} WHERE published_at IS NULL " +
                              $"ORDER BY sequence LIMIT {args.Add((long)(limit ?? plan.RelayBatchSize))} FOR UPDATE SKIP LOCKED", args);
        if (rows.Count == 0) return 0;
        foreach (var row in rows)
            transport.Publish((string)row[2]!, (string?)row[1], Encoding.UTF8.GetBytes(Canonical((string)row[3]!)));
        transport.Flush(); // throws on any failed delivery -> dispose rolls back -> rows stay unpublished
        var mark = new Args();
        var ids = string.Join(", ", rows.Select(r => mark.Add(Convert.ToString(r[0], System.Globalization.CultureInfo.InvariantCulture), "uuid")));
        unit.Exec($"UPDATE {table} SET published_at = now() WHERE id IN ({ids})", mark);
        unit.Commit();
        return rows.Count;
    }

    public int Drain()
    {
        var total = 0;
        int count;
        while ((count = PublishPending()) > 0) total += count;
        return total;
    }

    /// <summary>Compact JSON with keys sorted at every level (the Python relay's sort_keys, separators (",", ":")).</summary>
    public static string Canonical(string json) => Sort(JsonNode.Parse(json))!.ToJsonString();

    private static JsonNode? Sort(JsonNode? node) => node switch
    {
        JsonObject o => new JsonObject(o.OrderBy(p => p.Key, StringComparer.Ordinal).Select(p => KeyValuePair.Create(p.Key, Sort(p.Value?.DeepClone())))),
        JsonArray a => new JsonArray(a.Select(n => Sort(n?.DeepClone())).ToArray()),
        _ => node?.DeepClone(),
    };
}
