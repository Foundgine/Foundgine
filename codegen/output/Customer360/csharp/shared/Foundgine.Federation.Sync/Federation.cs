// UNCOMPILED: written without a .NET SDK in the sandbox. Port of runtime.py and __main__.py (the CLI logic, minus Npgsql/Kafka).
using System.Data.Common;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Wires the plan to databases and a transport: one connection per service database, the relay per publishing service and the
/// projection consumer per composing service. The project depends on the BCL only, so the host supplies the connection factory
/// (Npgsql: <c>id =&gt; new NpgsqlConnection(plan.ConnectionString(id))</c>) and the transport (a Kafka adapter behind <see cref="ITransport"/>).
/// </summary>
public sealed class Federation : IDisposable
{
    private readonly Func<string, DbConnection> connect;
    private readonly Dictionary<string, DbConnection> connections = new(StringComparer.Ordinal);

    public SyncPlan Plan { get; }
    public ITransport Transport { get; }
    public string Definitions { get; }

    public Federation(SyncPlan plan, ITransport transport, Func<string, DbConnection> connect, string definitions)
        => (Plan, Transport, this.connect, Definitions) = (plan, transport, connect, definitions);

    public static Federation Memory(SyncPlan plan, Func<string, DbConnection> connect, string definitions) =>
        new(plan, new MemoryTransport(plan.Partitions), connect, definitions);

    public DbConnection Conn(string serviceId)
    {
        if (!connections.TryGetValue(serviceId, out var c)) connections[serviceId] = c = connect(serviceId);
        return c;
    }

    public void Dispose()
    {
        foreach (var c in connections.Values) c.Dispose();
        connections.Clear();
    }

    public IReadOnlyList<string> ServiceIds => Plan.ServiceIds.ToList();
    public IReadOnlyList<string> Publishers => ServiceIds.Where(s => Plan.Service(s)["outbox"] is JsonObject).ToList();
    public IReadOnlyList<string> Composers => ServiceIds.Where(s => Plan.Service(s)["composition"] is JsonObject).ToList();

    public static string InstanceId(string serviceId) =>
        Environment.GetEnvironmentVariable("FOUNDGINE_INSTANCE_ID") is { Length: > 0 } id
            ? id : $"{serviceId}-{Environment.MachineName}-{Environment.ProcessId}";

    public IReadOnlyList<TopicSpec> Topics()
    {
        var file = System.IO.Path.Combine(Plan.GeneratedDirectory, "kafka", "topics.v1.json");
        var topics = JsonNode.Parse(File.ReadAllText(file))!["topics"].Objects();
        return topics.Select(t => new TopicSpec(t.Str("name"), t["partitions"]!.GetValue<int>())).ToList();
    }

    // ------------------------------------------------------------------------------------------------------------ steps

    public Dictionary<string, List<string>> Migrate(IEnumerable<string>? services = null) =>
        (services ?? ServiceIds).ToDictionary(s => s, s => Migrator.Migrate(Conn(s), Plan, s));

    public int EnsureTopics()
    {
        var topics = Topics();
        Transport.EnsureTopics(topics);
        return topics.Count;
    }

    public Dictionary<string, int> Seed(IEnumerable<string>? services = null, IReadOnlyCollection<string>? tenants = null) =>
        (services ?? Publishers).ToDictionary(s => s, s => Seeder.Seed(Plan, s, Conn(s), InstanceId(s), Definitions, tenants));

    public Dictionary<string, int> Relay(IEnumerable<string>? services = null) =>
        (services ?? Publishers).ToDictionary(s => s, s => new OutboxRelay(Plan, s, Conn(s), Transport).Drain());

    /// <summary>Default owner calls, through the owners' databases. Pass another <see cref="IOwners"/> to go through their APIs.</summary>
    public IOwners Owners => new DatabaseOwners(this);

    private sealed class DatabaseOwners(Federation federation) : IOwners
    {
        private OwnerStore Store(OwnerRequest r) => new(federation.Plan, r.Service, federation.Conn(r.Service), InstanceId(r.Service));

        public List<OwnerRow> Current(OwnerRequest r) => Store(r).Current(r.Model, r.Tenant, (r.Property, r.Key));

        public int Publish(OwnerRequest r) => Store(r).Snapshot(r.Model, tenant: r.Tenant, where: (r.Property, r.Key));
    }

    /// <summary>One composite, reconciled against its owners (<c>ProjectionConsumer.Reconcile</c>).</summary>
    public Dictionary<string, object?>? Query(string tenant, string key, IOwners? owners = null, DateTimeOffset? now = null) =>
        Consumer().Reconcile(tenant, key, owners ?? Owners, now);

    /// <summary>One composite at the workflow's declared consistency (<see cref="ProjectionConsumer.Read"/>).</summary>
    public Dictionary<string, object?>? Read(string tenant, string key, string workflow, bool requireVerified = false,
        IOwners? owners = null, DateTimeOffset? now = null) =>
        Consumer().Read(tenant, key, workflow, owners ?? Owners, requireVerified, now);

    public sealed record RepairResult(int Requested, int Republished, IReadOnlyList<string> Failed);

    /// <summary>Asks each owner to publish the rows the composite lacks; they arrive as ordinary events.</summary>
    public RepairResult Repair(IOwners? owners = null, DateTimeOffset? now = null)
    {
        owners ??= Owners;
        var requests = Consumer().ClaimRepairs(now);
        var republished = 0;
        var failed = new List<string>();
        foreach (var r in requests)
        {
            try { republished += owners.Publish(r); }
            catch (Exception e) // an owner that is down is asked again after the backoff
            {
                failed.Add($"{r.Service} {r.Model} {r.Tenant}/{r.Key}: {e.Message}");
            }
        }
        return new RepairResult(requests.Count, republished, failed);
    }

    public ProjectionConsumer Consumer(string? serviceId = null)
    {
        serviceId ??= Composers[0];
        return new ProjectionConsumer(Plan, serviceId, Conn(serviceId), Transport, InstanceId(serviceId));
    }

    public Dictionary<string, int> Consume(string? serviceId = null, int idlePolls = 1, TimeSpan pollTimeout = default, ITransportConsumer? consumer = null)
    {
        var projection = Consumer(serviceId);
        var handled = projection.Run(consumer, idlePolls: idlePolls, pollTimeout: pollTimeout);
        return new Dictionary<string, int>(projection.Stats) { ["handled"] = handled };
    }

    /// <summary>The composite rows, all tenants, tenant first (the same order as the Python <c>show</c>).</summary>
    public List<Dictionary<string, object?>> Show(string? serviceId = null)
    {
        var service = Plan.Service(serviceId ?? Composers[0]);
        var table = Plan.Table(service["composition"]!.Str("model"));
        var unit = new Unit(Conn(service.Str("id")));
        using (unit)
        {
            // column names come from the plan: the tenant column, then the model columns, then the bookkeeping ones
            var names = new List<string> { Plan.TenantColumn };
            names.AddRange(table["columns"].Objects().Select(c => c.Str("column")));
            var rows = new List<Dictionary<string, object?>>();
            var args = new Args();
            var select = $"SELECT {string.Join(", ", names.Select(Sql.Q))}, row_version, sync_status FROM {Sql.Q(table.Str("schema"), table.Str("table"))}";
            foreach (var r in unit.Query(select, args))
            {
                var row = new Dictionary<string, object?>(StringComparer.Ordinal);
                for (var i = 0; i < names.Count; i++) row[names[i]] = r[i];
                row["row_version"] = r[names.Count];
                row["sync_status"] = r[names.Count + 1];
                rows.Add(row);
            }
            var order = new[] { Plan.TenantColumn }.Concat(table["keyColumns"].Strings()).ToList();
            return rows.OrderBy(r => string.Join("\u0001", order.Select(c => Convert.ToString(r[c]))), StringComparer.Ordinal).ToList();
        }
    }
}

/// <summary>The sync commands (migrate, topics, seed, snapshot, relay, consume, query, repair, check-completeness, rebuild, show, demo).</summary>
public static class FederationCommands
{
    public static string? FindDefaultPlan()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var candidate = System.IO.Path.Combine(dir.FullName, "codegen", "output", Environment.GetEnvironmentVariable("FOUNDGINE_DEFINITION_SET") ?? "Customer360", "sync", "sync-plan.v1.json");
            if (File.Exists(candidate)) return candidate;
            candidate = System.IO.Path.Combine(dir.FullName, "sync", "sync-plan.v1.json");
            if (File.Exists(candidate)) return candidate;
        }
        return null;
    }

    public static string ConnectionString(SyncPlan plan, string serviceId)
    {
        var service = plan.Service(serviceId);
        var env = service["database"]!.Str("environment");
        return Environment.GetEnvironmentVariable(env) is { Length: > 0 } v ? v
            : throw new PlanException($"set {env} to the connection string of {service["database"]!.Str("secretRef")} (service {serviceId})");
    }

    private static void Report(TextWriter output, string label, object? value) =>
        output.WriteLine($"{label}: {JsonSerializer.Serialize(value)}");

    private static List<string>? Many(string[] args, string flag)
    {
        var values = new List<string>();
        for (var i = 0; i < args.Length - 1; i++) if (args[i] == flag) values.Add(args[i + 1]);
        return values.Count == 0 ? null : values;
    }

    private static string? One(string[] args, string flag) => Many(args, flag)?[0];

    /// <summary>Runs one command (<paramref name="args"/>[0]) against <paramref name="federation"/>; returns the process exit code.</summary>
    public static int Run(Federation federation, string[] args, TextWriter output, bool memory = false, CancellationToken cancel = default)
    {
        if (args.Length == 0) throw new PlanException("a command is required");
        var command = args[0];
        var rest = args[1..];
        var service = Many(rest, "--service");
        var tenants = Many(rest, "--tenant");
        var loop = rest.Contains("--loop");
        var interval = TimeSpan.FromMilliseconds(federation.Plan.Data["relay"]!["intervalMs"]!.GetValue<int>());
        switch (command)
        {
            case "migrate": Report(output, "migrated", federation.Migrate(service)); break;
            case "topics": Report(output, "topics", federation.EnsureTopics()); break;
            case "seed": Report(output, "seeded", federation.Seed(service, tenants)); break;
            case "snapshot":
                foreach (var s in service ?? federation.Publishers.ToList())
                {
                    var store = new OwnerStore(federation.Plan, s, federation.Conn(s), Federation.InstanceId(s));
                    var model = One(rest, "--model");
                    (string, string)? where = null;
                    if (One(rest, "--where") is { } clause)
                    {
                        var parts = clause.Split('=', 2);
                        if (parts.Length != 2 || tenants is null) throw new PlanException("--where needs Property=Value, --model and --tenant");
                        where = (parts[0], parts[1]);
                    }
                    Report(output, $"snapshot {s}", tenants is null ? store.Snapshot(model)
                        : tenants.ToDictionary(t => t, t => store.Snapshot(model, tenant: t, where: where)));
                }
                break;
            case "relay":
                do
                {
                    Report(output, "relayed", federation.Relay(service));
                    if (loop && cancel.WaitHandle.WaitOne(interval)) break;
                } while (loop && !cancel.IsCancellationRequested);
                break;
            case "consume":
                if (loop)
                {
                    var projection = federation.Consumer(service?[0]);
                    using var consumer = federation.Transport.Consumer(projection.Group, projection.Topics);
                    while (!cancel.IsCancellationRequested)
                    {
                        projection.Run(consumer, idlePolls: 1, pollTimeout: TimeSpan.FromSeconds(1));
                        projection.CheckCompleteness();
                    }
                    Report(output, "consumed", projection.Stats);
                }
                else Report(output, "consumed", federation.Consume(service?[0], idlePolls: 5, pollTimeout: TimeSpan.FromSeconds(1)));
                break;
            case "query":
                if (One(rest, "--tenant") is not { } queryTenant || One(rest, "--key") is not { } queryKey)
                    throw new PlanException("query needs --tenant and --key");
                output.WriteLine(JsonSerializer.Serialize(One(rest, "--workflow") is { } workflow
                    ? federation.Read(queryTenant, queryKey, workflow, rest.Contains("--verified"))
                    : federation.Query(queryTenant, queryKey)));
                break;
            case "repair":
                do
                {
                    Report(output, "repaired", federation.Repair());
                    if (loop && cancel.WaitHandle.WaitOne(interval)) break;
                } while (loop && !cancel.IsCancellationRequested);
                break;
            case "check-completeness": Report(output, "incomplete", federation.Consumer().CheckCompleteness()); break;
            case "rebuild":
            {
                var projection = federation.Consumer();
                if (rest.Contains("--replay"))
                {
                    projection.Reset();
                    using var consumer = federation.Transport.Consumer($"{projection.Group}-replay-{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}", projection.Topics);
                    var handled = projection.Run(consumer, idlePolls: 5, pollTimeout: TimeSpan.FromSeconds(1));
                    Report(output, "replayed", new Dictionary<string, int>(projection.Stats) { ["handled"] = handled });
                }
                Report(output, "rebuilt", projection.Rebuild());
                break;
            }
            case "show":
                foreach (var row in federation.Show()) output.WriteLine(JsonSerializer.Serialize(row));
                break;
            case "demo":
                Report(output, "migrated", federation.Migrate());
                Report(output, "topics", federation.EnsureTopics());
                Report(output, "seeded", federation.Seed());
                Report(output, "relayed", federation.Relay());
                Report(output, "consumed", federation.Consume(idlePolls: memory ? 1 : 10, pollTimeout: memory ? TimeSpan.Zero : TimeSpan.FromSeconds(1)));
                Report(output, "relayed", federation.Relay(federation.Composers)); // the composite's own events
                foreach (var row in federation.Show()) output.WriteLine(JsonSerializer.Serialize(row));
                break;
            default: throw new PlanException($"unknown command '{command}'");
        }
        return 0;
    }
}
