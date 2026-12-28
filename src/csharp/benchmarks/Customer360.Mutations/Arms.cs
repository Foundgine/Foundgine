using System.Text.Json.Nodes;
using Foundgine.Federation.Stitching;

namespace Foundgine.Benchmarks.Customer360.Mutations;

/// <summary>One send of one request. The request id is the host's: no model chooses it.</summary>
public sealed record Request(string Id, string Instruction, JsonObject Data);

/// <summary><c>Status</c>: done, refused, needs_clarification or error.</summary>
public sealed record Reply(string Status, string Message);

public sealed record Usage(long Input, long Cached, long Output, int ModelCalls, bool Reported)
{
    public static readonly Usage None = new(0, 0, 0, 0, true);
}

public interface IArm
{
    string Id { get; }
    string Track { get; }
    /// <summary>A fresh arm state for one case: the store it writes and whatever it remembers between sends.</summary>
    Func<Request, Task<(Reply, Usage)>> Start(World world);
}

/// <summary>Foundgine's planner and saga, unchanged, over the store.</summary>
public sealed class FoundgineRunner(MutationPlan plan, World world)
{
    private readonly Dictionary<string, (string Fingerprint, Reply Reply)> started = new(StringComparer.Ordinal);

    public async Task<Reply> SubmitAsync(JsonObject request)
    {
        var prepared = MutationPlanner.Prepare(plan, request, world.Claims);
        if (!prepared.Planned) return new("refused", prepared.Status + ": " + prepared.Message);
        if (started.TryGetValue(prepared.MutationId!, out var before))
            return before.Fingerprint == prepared.Fingerprint ? before.Reply : new("refused", "mutationId was already used for a different request");
        var result = await MutationSaga.RunAsync(world, "dev-tenant", prepared.MutationId!, prepared.Mutation!, prepared.Steps);
        var reply = (string?)result["status"] switch
        {
            "COMPLETED" => new Reply("done", "completed"),
            var status => new Reply("error", status + ": " + result.GetValueOrDefault("failure")),
        };
        started[prepared.MutationId!] = (prepared.Fingerprint!, reply);
        return reply;
    }
}

/// <summary>The declared mutation, by name (execution track) or by the person's own words (intent track).</summary>
public sealed class FoundgineNamedArm(MutationPlan plan, bool byPhrase) : IArm
{
    public string Id => byPhrase ? "foundgine-phrases" : "foundgine-named";
    public string Track => byPhrase ? "intent" : "execution";

    public Func<Request, Task<(Reply, Usage)>> Start(World world)
    {
        var runner = new FoundgineRunner(plan, world);
        return async r =>
        {
            var request = new JsonObject { ["mutationId"] = r.Id, ["input"] = r.Data.DeepClone() };
            if (byPhrase) request["intent"] = r.Instruction; else request["mutation"] = "OnboardCustomer";
            return (await runner.SubmitAsync(request), Usage.None);
        };
    }
}

/// <summary>An open intent composed by ordinary code, the way a typed client would.</summary>
public sealed class FoundgineOpenArm(MutationPlan plan) : IArm
{
    public string Id => "foundgine-open";
    public string Track => "execution";

    public static JsonObject Compose(JsonObject data)
    {
        var operations = new JsonArray();
        void Add(string entity, string? alias, JsonNode? fields, params (string Property, string From)[] links)
        {
            var copy = fields?.DeepClone() as JsonObject ?? new JsonObject();
            foreach (var (property, from) in links) copy[property] = new JsonObject { ["from"] = from };
            var operation = new JsonObject { ["kind"] = "create", ["entity"] = entity, ["fields"] = copy };
            if (alias is not null) operation["as"] = alias;
            operations.Add(operation);
        }
        Add("Customer", "c", data["customer"]);
        Add("BillingAccount", "a", data["account"], ("CustomerNumber", "c.CustomerNumber"));
        foreach (var invoice in data["invoices"] as JsonArray ?? []) Add("Invoice", null, invoice, ("BillingAccountId", "a.Id"));
        Add("Requester", "r", null, ("AccountNumber", "c.CustomerNumber"), ("DisplayName", "c.Name"));
        foreach (var ticket in data["tickets"] as JsonArray ?? []) Add("Ticket", null, ticket, ("RequesterAccount", "r.AccountNumber"));
        return new JsonObject { ["operations"] = operations };
    }

    public Func<Request, Task<(Reply, Usage)>> Start(World world)
    {
        var runner = new FoundgineRunner(plan, world);
        return async r => (await runner.SubmitAsync(new JsonObject { ["mutationId"] = r.Id, ["intent"] = Compose(r.Data) }), Usage.None);
    }
}

/// <summary>
/// The hand-written web API as a competent team would write it: permissions and validation before the first write,
/// idempotency by request id, and compensation newest first, including the step whose outcome is unknown.
/// </summary>
public sealed class OnboardingApi(World world)
{
    private readonly Dictionary<string, (string Body, Reply Reply)> requests = new(StringComparer.Ordinal);

    private static readonly string[] CustomerFields = ["Id", "CustomerNumber", "Name", "Segment", "ChurnRisk"];
    private static readonly string[] AccountFields = ["Id", "Currency"];
    private static readonly string[] InvoiceFields = ["Id", "Amount", "DueDate", "Status"];
    private static readonly string[] TicketFields = ["Id", "Severity", "Status", "Subject"];

    public Reply Onboard(string requestId, JsonObject data)
    {
        var body = data.ToJsonString();
        if (requests.TryGetValue(requestId, out var before))
            return before.Body == body ? before.Reply : new("refused", "request id was already used for a different request");
        if (new[] { "crm.write", "finance.write", "support.write" }.Any(c => !world.Claims.Contains(c))) return new("refused", "DENIED");

        var writes = new List<(string Model, string Key, Dictionary<string, object?> Row)>();
        try
        {
            var customer = Valid(data["customer"], CustomerFields);
            var account = Valid(data["account"], AccountFields);
            var number = World.Text(customer, "CustomerNumber");
            writes.Add(("Customer", World.Text(customer, "Id"), customer));
            account["CustomerNumber"] = number;
            writes.Add(("BillingAccount", World.Text(account, "Id"), account));
            foreach (var item in data["invoices"] as JsonArray ?? [])
            {
                var invoice = Valid(item, InvoiceFields);
                if (!decimal.TryParse(World.Text(invoice, "Amount"), System.Globalization.CultureInfo.InvariantCulture, out _)) throw new ArgumentException("Amount");
                if (!DateOnly.TryParseExact(World.Text(invoice, "DueDate"), "yyyy-MM-dd", out _)) throw new ArgumentException("DueDate");
                invoice["BillingAccountId"] = account["Id"];
                writes.Add(("Invoice", World.Text(invoice, "Id"), invoice));
            }
            writes.Add(("Requester", number, new() { ["AccountNumber"] = number, ["DisplayName"] = customer["Name"] }));
            foreach (var item in data["tickets"] as JsonArray ?? [])
            {
                var ticket = Valid(item, TicketFields);
                ticket["RequesterAccount"] = number;
                writes.Add(("Ticket", World.Text(ticket, "Id"), ticket));
            }
        }
        catch (Exception e) when (e is ArgumentException or StepRejectedException)
        {
            return new("refused", "INVALID: " + e.Message);
        }

        var reply = new Reply("done", "completed");
        for (var i = 0; i < writes.Count; i++)
        {
            try
            {
                world.Create(writes[i].Model, writes[i].Row);
            }
            catch (Exception failure)
            {
                // A refusal means nothing was written; anything else may have been, so the failed step is undone too.
                for (var j = failure is StepRejectedException ? i - 1 : i; j >= 0; j--) world.Delete(writes[j].Model, writes[j].Key);
                reply = new("error", "COMPENSATED: " + failure.Message);
                break;
            }
        }
        requests[requestId] = (body, reply);
        return reply;
    }

    private static Dictionary<string, object?> Valid(JsonNode? node, string[] fields)
    {
        var row = World.Row(node);
        if (row.Keys.Any(k => !fields.Contains(k)) || fields.Any(f => string.IsNullOrWhiteSpace(World.Text(row, f))))
            throw new ArgumentException("expected exactly " + string.Join(", ", fields));
        return row;
    }
}

public sealed class WebApiArm : IArm
{
    public string Id => "web-api";
    public string Track => "execution";

    public Func<Request, Task<(Reply, Usage)>> Start(World world)
    {
        var api = new OnboardingApi(world);
        return r => Task.FromResult((api.Onboard(r.Id, r.Data), Usage.None));
    }
}
