// UNCOMPILED: written without a .NET SDK in the sandbox. Port of src/federation/java/.../sync/MutationStore.java.
using System.Data.Common;
using Foundgine.Workflow;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Owner side of a saga step. The step record, the row and its outbox event commit in one transaction, so a retried apply or
/// compensate has no second effect, and a compensation that arrives first bars the late apply.
/// </summary>
public sealed class MutationStore
{
    /// <summary>The step cannot be done: the row exists, was changed since, is referenced, or the step was compensated.</summary>
    public sealed class Conflict(string message) : Exception(message);

    public sealed record Applied(string EventId, long Version);

    private sealed class StepRecord
    {
        public string Status = "";
        public string? Model, Hash, Key, EventId;
        public long Version;
    }

    private readonly SyncPlan plan;
    private readonly JsonObject service;
    private readonly DbConnection connection;
    private readonly string instance;
    private readonly string steps;

    public MutationStore(SyncPlan plan, string serviceId, DbConnection connection, string instance)
    {
        this.plan = plan;
        service = plan.Service(serviceId);
        this.connection = connection;
        this.instance = instance;
        var ledger = service["mutationLedger"] as JsonObject
                     ?? throw new PlanException($"service '{serviceId}' takes part in no declared mutation");
        steps = Sql.Q(service.Str("schema"), ledger.Str("steps"));
    }

    private OwnerStore Owner() => new(plan, service.Str("id"), connection, instance);

    /// <summary>Inserts the step row (null returned), or returns the existing one locked. A concurrent duplicate waits on the primary key here.</summary>
    private StepRecord? Claim(Unit unit, string tenant, string mutationId, string stepId, string status)
    {
        var a = new Args();
        var inserted = unit.Exec($"INSERT INTO {steps} ({Sql.Q(plan.TenantColumn)}, mutation_id, step_id, status) VALUES (" +
                                 $"{a.Add(tenant)}, {a.Add(mutationId)}, {a.Add(stepId)}, {a.Add(status)}) ON CONFLICT DO NOTHING", a);
        if (inserted == 1) return null;
        var s = new Args();
        var row = unit.One($"SELECT status, model, request_hash, CAST(row_key AS text), row_version, event_id FROM {steps} WHERE " +
                           $"{Sql.Q(plan.TenantColumn)} = {s.Add(tenant)} AND mutation_id = {s.Add(mutationId)} AND step_id = {s.Add(stepId)} FOR UPDATE", s)
                  ?? throw new InvalidOperationException("mutation step vanished while locked");
        return new StepRecord
        {
            Status = (string)row[0]!,
            Model = row[1] as string,
            Hash = row[2] is null ? null : Convert.ToString(row[2], CultureInfo.InvariantCulture)!.Trim(),
            Key = row[3] as string,
            Version = row[4] is null ? 0 : Convert.ToInt64(row[4], CultureInfo.InvariantCulture),
            EventId = row[5] is null ? null : Convert.ToString(row[5], CultureInfo.InvariantCulture),
        };
    }

    private static void Check(string? id)
    {
        if (string.IsNullOrWhiteSpace(id) || id.Length > 128) throw new ArgumentException("mutationId and stepId must be 1-128 characters");
    }

    public Applied Apply(string mutationId, string stepId, string model, IReadOnlyDictionary<string, object?> data, string tenant)
    {
        Check(mutationId);
        Check(stepId);
        tenant = Tenancy.Check(tenant);
        var modelId = plan.ModelId(service, model);
        var table = plan.Table(modelId);
        var hash = Sha256(modelId + Canonical(data));
        try
        {
            using var unit = new Unit(connection);
            var existing = Claim(unit, tenant, mutationId, stepId, "applying");
            if (existing is not null)
            {
                if (existing.Status == "compensated") throw new Conflict($"step {stepId} was already compensated");
                if (hash != existing.Hash) throw new Conflict($"step {stepId} was applied with other data");
                return new Applied(existing.EventId!, existing.Version);
            }
            var written = Owner().Insert(unit, table, data, mutationId, tenant)
                          ?? throw new Conflict($"{modelId} already exists");
            var row = written["data"]!.AsObject();
            var key = new JsonObject();
            foreach (var k in table["key"].Strings()) key[k] = row[k]?.DeepClone();
            var version = long.Parse(written["aggregate"]!["version"]!.ToJsonString(), CultureInfo.InvariantCulture);
            var eventId = written.Str("id");
            var a = new Args();
            unit.Exec($"UPDATE {steps} SET status = 'applied', model = {a.Add(modelId)}, request_hash = {a.Add(hash)}, " +
                      $"row_key = {a.Add(OutboxRelay.Canonical(key.ToJsonString()), "jsonb")}, row_version = {a.Add(version)}, " +
                      $"event_id = {a.Add(eventId)}, updated_at = now() WHERE {Sql.Q(plan.TenantColumn)} = {a.Add(tenant)} " +
                      $"AND mutation_id = {a.Add(mutationId)} AND step_id = {a.Add(stepId)}", a);
            unit.Commit();
            return new Applied(eventId, version);
        }
        catch (DbException e) when (IsPermanent(e))
        {
            throw new Conflict($"the database refused the step (SQLSTATE {e.SqlState})");
        }
    }

    /// <summary>True when a row was removed; false when there was nothing to remove (the step is then barred).</summary>
    public bool Compensate(string mutationId, string stepId, string tenant)
    {
        Check(mutationId);
        Check(stepId);
        tenant = Tenancy.Check(tenant);
        try
        {
            using var unit = new Unit(connection);
            var existing = Claim(unit, tenant, mutationId, stepId, "compensated");
            if (existing is null)
            {
                unit.Commit();
                return false;
            }
            if (existing.Status == "compensated") return existing.EventId is not null; // replay keeps the first answer
            var key = JsonNode.Parse(existing.Key!)!.AsObject().ToDictionary(p => p.Key, p => Values.FromJson(p.Value), StringComparer.Ordinal);
            var removed = Owner().Remove(unit, plan.Table(existing.Model!), key, existing.Version, mutationId, tenant);
            var a = new Args();
            unit.Exec($"UPDATE {steps} SET status = 'compensated', updated_at = now() WHERE {Sql.Q(plan.TenantColumn)} = {a.Add(tenant)} " +
                      $"AND mutation_id = {a.Add(mutationId)} AND step_id = {a.Add(stepId)}", a);
            unit.Commit();
            return removed;
        }
        catch (DbException e) when (IsPermanent(e))
        {
            throw new Conflict($"the database refused the step (SQLSTATE {e.SqlState})");
        }
    }

    /// <summary>Constraint and value errors (SQLSTATE classes 23 and 22) cannot succeed on retry.</summary>
    private static bool IsPermanent(DbException e) => e.SqlState is { } s && (s.StartsWith("23", StringComparison.Ordinal) || s.StartsWith("22", StringComparison.Ordinal));

    /// <summary>Canonical JSON (sorted keys, compact) of the request data, so a retry with the same data hashes the same.</summary>
    private static string Canonical(IReadOnlyDictionary<string, object?> data)
    {
        var json = new JsonObject();
        foreach (var (k, v) in data) json[k] = Values.ToJson(v);
        // Hashed, so it must match Java's Json.canonical character for character.
        return WorkflowJson.Canonical(WorkflowJson.Parse(json.ToJsonString()));
    }

    private static string Sha256(string text) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text))).ToLowerInvariant();
}
