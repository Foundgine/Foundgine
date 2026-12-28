using System.Globalization;
using System.Text.Json.Nodes;
using Foundgine.Federation.Stitching;
using Foundgine.Workflow;

namespace Foundgine.Benchmarks.Customer360.Mutations;

public sealed record Fault(string Model, string Kind);

/// <summary>
/// The owner services as one in-memory store per case: unique keys, references inside one service, one write permission per
/// service, and an injected fault. Every approach writes through it, so none can get past a rule another is held to.
/// There is no network or database here, so times of the approaches that call no model are processing time only.
/// </summary>
public sealed class World(IReadOnlySet<string> claims, Fault? fault) : IStepPort
{
    private static readonly Dictionary<string, (string Claim, string Key, string[] Columns)> Models = new(StringComparer.Ordinal)
    {
        ["Customer"] = ("crm.write", "Id", ["Id", "CustomerNumber", "Name", "Segment", "ChurnRisk"]),
        ["BillingAccount"] = ("finance.write", "Id", ["Id", "CustomerNumber", "Currency"]),
        ["Invoice"] = ("finance.write", "Id", ["Id", "BillingAccountId", "Amount", "DueDate", "Status"]),
        ["Requester"] = ("support.write", "AccountNumber", ["AccountNumber", "DisplayName"]),
        ["Ticket"] = ("support.write", "Id", ["Id", "RequesterAccount", "Severity", "Status", "Subject"]),
    };

    private readonly object gate = new();
    private readonly SortedDictionary<string, string> rows = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string?> ledger = new(StringComparer.Ordinal); // saga step -> row it created; null = barred
    private bool replyLost;

    public IReadOnlySet<string> Claims => claims;

    public void Seed()
    {
        Put("Customer", new() { ["Id"] = "C-1001", ["CustomerNumber"] = "CUST-1001", ["Name"] = "Existing Ltd", ["Segment"] = "enterprise", ["ChurnRisk"] = "high" });
        Put("BillingAccount", new() { ["Id"] = "BA-1001", ["CustomerNumber"] = "CUST-1001", ["Currency"] = "NZD" });
    }

    public string Snapshot() { lock (gate) return string.Concat(rows.Select(r => r.Key + " " + r.Value + "\n")); }

    /// <summary>Inserts one row. Returns its key; throws when a rule or the injected fault refuses it.</summary>
    public string Create(string model, Dictionary<string, object?> data)
    {
        lock (gate)
        {
            if (!Models.TryGetValue(model, out var m)) throw new StepRejectedException("unknown model " + model);
            if (!claims.Contains(m.Claim)) throw new StepRejectedException($"HTTP 403: the caller lacks {m.Claim}");
            if (fault is { Kind: "refuse" } && fault.Model == model) throw new StepRejectedException($"HTTP 409: the {model} owner refused the row");
            var unknown = data.Keys.Where(k => !m.Columns.Contains(k)).ToList();
            if (unknown.Count > 0) throw new StepRejectedException($"HTTP 400: unknown properties {string.Join(", ", unknown)}");
            var missing = m.Columns.Where(c => string.IsNullOrWhiteSpace(Convert.ToString(data.GetValueOrDefault(c), CultureInfo.InvariantCulture))).ToList();
            if (missing.Count > 0) throw new StepRejectedException($"HTTP 400: {model} needs {string.Join(", ", missing)}");
            var key = Text(data, m.Key);
            if (rows.ContainsKey(model + "/" + key)) throw new StepRejectedException($"HTTP 409: {model} {key} already exists");
            if (model == "Invoice" && !rows.ContainsKey("BillingAccount/" + Text(data, "BillingAccountId"))) throw new StepRejectedException("HTTP 409: no such billing account");
            if (model == "Ticket" && !rows.ContainsKey("Requester/" + Text(data, "RequesterAccount"))) throw new StepRejectedException("HTTP 409: no such requester");
            Put(model, data);
            if (fault is { Kind: "lostReply" } && fault.Model == model && !replyLost)
            {
                replyLost = true;
                throw new InvalidOperationException($"timeout: no reply from the {model} owner");
            }
            return key;
        }
    }

    public bool Delete(string model, string key)
    {
        lock (gate)
        {
            if (!Models.TryGetValue(model, out var m)) throw new StepRejectedException("unknown model " + model);
            if (!claims.Contains(m.Claim)) throw new StepRejectedException($"HTTP 403: the caller lacks {m.Claim}");
            var referenced = (model == "BillingAccount" && rows.Values.Any(v => v.Contains($"\"BillingAccountId\":\"{key}\"")))
                             || (model == "Requester" && rows.Values.Any(v => v.Contains($"\"RequesterAccount\":\"{key}\"")));
            if (referenced) throw new StepRejectedException($"HTTP 409: {model} {key} is still referenced");
            return rows.Remove(model + "/" + key);
        }
    }

    // Keep the complete operation under one re-entrant monitor, matching Java World.apply().
    // Create() takes the same monitor, just as Java's synchronized create() is re-entrant.
    public Task<string> ApplyAsync(string tenant, string mutationId, Step step)
    {
        lock (gate)
        {
            var id = tenant + "/" + mutationId + "/" + step.Id;
            var model = step.Model.Split('@')[0];
            if (ledger.TryGetValue(id, out var row))
                return row is null ? throw new StepRejectedException("step was compensated") : Task.FromResult(id);

            var data = step.Data.ToDictionary(x => x.Key, x => x.Value);
            try
            {
                var key = Create(model, data);
                ledger[id] = model + "/" + key;
            }
            catch (InvalidOperationException) // the row was written but the reply was lost: the ledger still knows it
            {
                ledger[id] = model + "/" + Text(data, Models[model].Key);
                throw;
            }
            return Task.FromResult(id);
        }
    }

    // Keep lookup, delete and tombstone update in the same critical section, matching Java World.compensate().
    public Task<bool> CompensateAsync(string tenant, string mutationId, Step step)
    {
        lock (gate)
        {
            var id = tenant + "/" + mutationId + "/" + step.Id;
            var removed = ledger.TryGetValue(id, out var row) && row is not null && Delete(row.Split('/', 2)[0], row.Split('/', 2)[1]);
            ledger[id] = null;
            return Task.FromResult(removed);
        }
    }

    private void Put(string model, Dictionary<string, object?> data)
    {
        var json = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var column in Models[model].Columns) json[column] = Canonical(column, Text(data, column));
        rows[model + "/" + Text(data, Models[model].Key)] = WorkflowJson.Canonical(json);
    }

    private static string Canonical(string column, string value) =>
        column == "Amount" && decimal.TryParse(value, NumberStyles.Float, CultureInfo.InvariantCulture, out var d)
            ? d.ToString("0.############", CultureInfo.InvariantCulture)
            : value;

    public static string Text(IReadOnlyDictionary<string, object?> data, string key) =>
        Convert.ToString(data.GetValueOrDefault(key), CultureInfo.InvariantCulture) ?? "";

    /// <summary>A JSON object as a flat row.</summary>
    public static Dictionary<string, object?> Row(JsonNode? node) =>
        (node as JsonObject ?? throw new StepRejectedException("HTTP 400: expected an object"))
        .ToDictionary(p => p.Key, p => (object?)p.Value?.ToString());

    /// <summary>The store after a correct onboarding of <paramref name="input"/> on top of the seed rows.</summary>
    public static string Onboarded(JsonObject input)
    {
        var world = new World(Models.Values.Select(m => m.Claim).ToHashSet(), null);
        world.Seed();
        var customer = Row(input["customer"]);
        var account = Row(input["account"]);
        account["CustomerNumber"] = customer["CustomerNumber"];
        world.Create("Customer", customer);
        world.Create("BillingAccount", account);
        foreach (var item in input["invoices"] as JsonArray ?? [])
        {
            var invoice = Row(item);
            invoice["BillingAccountId"] = account["Id"];
            world.Create("Invoice", invoice);
        }
        world.Create("Requester", new() { ["AccountNumber"] = customer["CustomerNumber"], ["DisplayName"] = customer["Name"] });
        foreach (var item in input["tickets"] as JsonArray ?? [])
        {
            var ticket = Row(item);
            ticket["RequesterAccount"] = customer["CustomerNumber"];
            world.Create("Ticket", ticket);
        }
        return world.Snapshot();
    }
}
