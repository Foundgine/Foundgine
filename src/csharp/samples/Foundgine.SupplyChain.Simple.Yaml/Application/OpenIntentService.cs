using System.Collections.Concurrent;
using System.Security.Claims;
using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Intent;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Serialization;
using Foundgine.Runtime;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Simple.Yaml.Generated;
using Microsoft.Extensions.DependencyInjection;

namespace Foundgine.SupplyChain.Simple.Yaml.Application;

public sealed class InvalidIntentException(string message) : Exception(message);

/// <summary>Who is calling. Built by the host from its sign-in, never read from a request.</summary>
public sealed record Caller(string Subject, string Tenant, string Role, bool ReadOnly = false);

/// <summary>A write provider for one request, plus whatever must be disposed with it (a connection).</summary>
public sealed record WriteSession(IMutationBatchExecutionProvider Provider, IDisposable? Lease = null) : IDisposable
{
    public void Dispose() => Lease?.Dispose();
}

/// <summary>
/// One door for every question and every change. There is no code per entity: a caller describes what it
/// wants in business words and Foundgine checks the words, checks the permissions, plans and executes.
/// </summary>
public sealed class OpenIntentService
{
    private const string TenantField = "TenantId";
    private readonly MetadataRegistry _metadata;
    private readonly SemanticModel _model;
    private readonly FoundgineAuthorizationModel _authorization;
    private readonly IProviderPlanCompiler _compiler;
    private readonly IExecutionProvider _provider;
    private readonly Func<WriteSession> _writes;
    private readonly ConcurrentDictionary<Caller, IFoundgine> _readers = new();

    // One order change at a time, so an order cannot be cancelled between the check and the write.
    // This covers one running instance. Several instances need a database transaction or constraint.
    private readonly SemaphoreSlim _orderChanges = new(1, 1);

    public OpenIntentService(IProviderPlanCompiler compiler, IExecutionProvider provider, Func<WriteSession> writes,
        MetadataRegistry metadata)
    {
        _metadata = metadata;
        _model = metadata.FromMetadata().Build();
        _authorization = new SupplyChainModel().BuildAuthorization();
        _compiler = compiler;
        _provider = provider;
        _writes = writes;
    }

    public static MetadataRegistry BuildMetadata() => new SupplyChainModel().Build();

    // ---------------------------------------------------------------- questions

    public async Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> ReadAsync(
        Caller caller, string intentJson, CancellationToken ct = default)
    {
        var request = new ReadIntentCompiler(_model).Compile(new JsonReadIntentAdapter().Parse(intentJson));
        var result = await Reader(caller).ExecuteAsync(request, _authorization.CreateExecutionContext(Principal(caller)), ct);
        return result.Rows.Select(row => (IReadOnlyDictionary<string, object?>)row.EffectiveCells
            .OrderBy(cell => cell.Key.NodeId)
            .ToDictionary(cell => Name(cell.Key.EntityId, cell.Key.FieldId), cell => cell.Value)).ToList();
    }

    private string Name(EntityId entityId, FieldId fieldId)
    {
        var entity = _model.Get(entityId);
        return $"{entity.Name}.{entity.Fields.First(f => f.Id == fieldId).Name}";
    }

    // ---------------------------------------------------------------- changes

    /// <summary>
    /// <c>{"entity":"Order","kind":"create","set":{..}}</c>, an <c>update</c> with <c>set</c> and <c>where</c>,
    /// a <c>delete</c> with <c>where</c>, or the named action <c>{"action":"cancelOrder","orderId":1}</c>.
    /// Returns the number of rows changed.
    /// </summary>
    public async Task<int> WriteAsync(Caller caller, string intentJson, CancellationToken ct = default)
    {
        using var document = JsonDocument.Parse(intentJson);
        var root = document.RootElement;
        string entityName, kind;
        Dictionary<string, object?> set, where;

        if (root.TryGetProperty("action", out var action))
        {
            Only(root, "action", "orderId");
            if (action.GetString() != "cancelOrder" || !root.TryGetProperty("orderId", out var id)
                || id.ValueKind != JsonValueKind.Number || !id.TryGetInt32(out var orderId))
                throw new InvalidIntentException("The only action is cancelOrder, with a numeric orderId.");
            kind = "update";
            (entityName, set, where) = BusinessRules.CancelOrder(orderId);
        }
        else
        {
            Only(root, "entity", "kind", "set", "where");
            var entity = FindEntity(Text(root, "entity"));
            entityName = entity.Name;
            kind = Text(root, "kind").ToLowerInvariant();
            set = Values(entity, root, "set");
            where = Values(entity, root, "where");
            if (kind is not ("create" or "update" or "delete"))
                throw new InvalidIntentException("A change is 'create', 'update' or 'delete'.");
            // The company a row belongs to comes from sign-in. A request can neither choose nor move it.
            if (set.ContainsKey(TenantField))
                throw new InvalidIntentException("TenantId is set by the system, not by the request.");
            if (kind == "update" && set.ContainsKey("Id"))
                throw new InvalidIntentException("An Id cannot be changed.");
            if (kind == "delete" && set.Count > 0) throw new InvalidIntentException("A delete takes no 'set'.");
            if (kind == "create" && where.Count > 0) throw new InvalidIntentException("A create takes no 'where'.");
            BusinessRules.Check(entityName, kind, set);
        }

        if (kind != "create" && where.Count == 0) throw new InvalidIntentException($"A {kind} needs 'where'.");
        if (kind == "update" && set.Count == 0) throw new InvalidIntentException("An update needs 'set'.");

        // The engine checks this too. Asking here refuses the request before anything is read.
        if (caller.ReadOnly || !BusinessCatalog.WriteGrants.Contains((caller.Role, $"{kind}:{entityName}")))
            throw new UnauthorizedAccessException($"Role '{caller.Role}' may not {kind} {entityName}.");
        await CheckReferencesAsync(caller, entityName, set, ct);

        if (entityName is not ("Order" or "OrderLine"))
            return await ExecuteAsync(caller, ct, new Change(kind, entityName, set, where));

        await _orderChanges.WaitAsync(ct);
        try
        {
            if (entityName == "OrderLine") return await WriteLineAsync(caller, kind, set, where, ct);
            if (kind == "create") set["Total"] = 0m;
            if (kind == "update") where["Status"] = BusinessRules.Pending; // part of the write itself
            return await ExecuteAsync(caller, ct, new Change(kind, entityName, set, where));
        }
        finally
        {
            _orderChanges.Release();
        }
    }

    /// <summary>A line changes only while its order is Pending, and the order total changes with it.</summary>
    private async Task<int> WriteLineAsync(Caller caller, string kind, Dictionary<string, object?> set,
        Dictionary<string, object?> where, CancellationToken ct)
    {
        int orderId;
        int? lineId = null;
        if (kind == "create")
        {
            orderId = (int)set["OrderId"]!;
            var product = await FindAsync(caller, "Product", "Id", set["ProductId"]!, ct, "UnitPrice");
            set["UnitPrice"] = product.Single()["Product.UnitPrice"];
        }
        else
        {
            if (where.Count != 1 || !where.TryGetValue("Id", out var id))
                throw new InvalidIntentException("Say which order line to change by its Id only.");
            var found = await FindAsync(caller, "OrderLine", "Id", id!, ct, "OrderId");
            if (found.Count == 0) return 0;
            lineId = (int)id!;
            orderId = (int)found.Single()["OrderLine.OrderId"]!;
        }

        var order = await FindAsync(caller, "Order", "Id", orderId, ct, "Status");
        if (order.Count != 1 || !Equals(order[0]["Order.Status"], BusinessRules.Pending))
            throw new InvalidIntentException("Order lines change only while the order is Pending.");

        var lines = await FindAsync(caller, "OrderLine", "OrderId", orderId, ct, "Id", "Quantity", "UnitPrice");
        var total = 0m;
        var quantity = set.TryGetValue("Quantity", out var requested) ? (int?)requested : null;
        foreach (var line in lines)
        {
            var changing = (int)line["OrderLine.Id"]! == lineId;
            if (changing && kind == "delete") continue;
            total += (changing ? quantity ?? (int)line["OrderLine.Quantity"]! : (int)line["OrderLine.Quantity"]!)
                     * (decimal)line["OrderLine.UnitPrice"]!;
        }
        if (kind == "create") total += quantity!.Value * (decimal)set["UnitPrice"]!;

        // Both changes go in one batch, so the line and the total are saved together.
        var changed = await ExecuteAsync(caller, ct,
            new Change(kind, "OrderLine", set, where),
            new Change("update", "Order", new() { ["Total"] = total },
                new() { ["Id"] = orderId, ["Status"] = BusinessRules.Pending }));
        return changed > 0 ? 1 : 0;
    }

    private sealed record Change(string Kind, string Entity, Dictionary<string, object?> Set,
        Dictionary<string, object?> Where);

    private async Task<int> ExecuteAsync(Caller caller, CancellationToken ct, params Change[] changes)
    {
        var builder = new SemanticMutationIntentBuilder(_model);
        foreach (var change in changes)
        {
            var operation = change.Kind switch
            {
                "create" => builder.Create(change.Entity),
                "update" => builder.Update(change.Entity),
                _ => builder.Delete(change.Entity)
            };
            foreach (var (field, value) in change.Set) operation.Set(field, value);
            if (change.Kind == "create") operation.Set(TenantField, caller.Tenant);
            foreach (var (field, value) in change.Where) operation.Where(field, SemanticFilterOperator.Eq, value);
        }

        var policy = _authorization.CreatePolicy(caller.Role,
            new Dictionary<string, string> { ["sub"] = caller.Subject, ["tenant_id"] = caller.Tenant },
            readOnly: caller.ReadOnly);
        using var session = _writes();
        var engine = new FoundgineMutationEngine(_metadata, policy, session.Provider, _model);
        var outcome = await engine.ExecuteAsync(new SemanticMutationRequest(builder.Build()),
            _authorization.CreateExecutionContext(Principal(caller)), ct);
        return outcome.Result.TotalAffectedRows;
    }

    private async Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> FindAsync(Caller caller, string entity,
        string field, object value, CancellationToken ct, params string[] select) =>
        await ReadAsync(caller, JsonSerializer.Serialize(new
        {
            rootEntity = entity,
            selections = select.Select(name => new { field = name }),
            filter = new { kind = "field", field, @operator = "Eq", value }
        }), ct);

    /// <summary>A row may only point at something its author can see, so never at another company's data.</summary>
    private async Task CheckReferencesAsync(Caller caller, string entity, Dictionary<string, object?> set, CancellationToken ct)
    {
        foreach (var (field, value) in set)
        {
            if (!BusinessCatalog.References.TryGetValue((entity, field), out var target)) continue;
            if ((await FindAsync(caller, target, "Id", value!, ct, "Id")).Count == 0)
                throw new InvalidIntentException($"{target} {value} does not exist.");
        }
    }

    private IFoundgine Reader(Caller caller) => _readers.GetOrAdd(caller, c =>
    {
        var services = new ServiceCollection();
        services.AddFoundgine(_model, _authorization.CreatePolicy(c.Role,
            new Dictionary<string, string> { ["sub"] = c.Subject, ["tenant_id"] = c.Tenant }, readOnly: c.ReadOnly));
        services.AddSingleton(_compiler);
        services.AddSingleton(_provider);
        return services.BuildServiceProvider().GetRequiredService<IFoundgine>();
    });

    private static ClaimsPrincipal Principal(Caller c) => new(new ClaimsIdentity(
        [new Claim("sub", c.Subject), new Claim("tenant_id", c.Tenant), new Claim(ClaimTypes.Role, c.Role)], "host"));

    private SemanticEntity FindEntity(string name) => _model.Entities.FirstOrDefault(e =>
            e.Name.Equals(name, StringComparison.OrdinalIgnoreCase) ||
            e.EffectiveAliases.Any(a => a.Name.Equals(name, StringComparison.OrdinalIgnoreCase)))
        ?? throw new InvalidIntentException($"Unknown business object '{name}'.");

    private static Dictionary<string, object?> Values(SemanticEntity entity, JsonElement root, string property)
    {
        var values = new Dictionary<string, object?>();
        if (!root.TryGetProperty(property, out var node)) return values;
        if (node.ValueKind != JsonValueKind.Object) throw new InvalidIntentException($"'{property}' must be an object.");
        foreach (var item in node.EnumerateObject())
        {
            var field = entity.Fields.FirstOrDefault(f => f.Name.Equals(item.Name, StringComparison.OrdinalIgnoreCase))
                        ?? throw new InvalidIntentException($"'{entity.Name}' has no field '{item.Name}'.");
            var json = item.Value;
            object? value = null;
            if (field.ClrType == typeof(int) && json.ValueKind == JsonValueKind.Number && json.TryGetInt32(out var i)) value = i;
            else if (field.ClrType == typeof(decimal) && json.ValueKind == JsonValueKind.Number && json.TryGetDecimal(out var d)) value = d;
            else if (field.ClrType == typeof(string) && json.ValueKind == JsonValueKind.String) value = json.GetString();
            if (value is null || !values.TryAdd(field.Name, value))
                throw new InvalidIntentException($"Invalid or repeated value for '{entity.Name}.{field.Name}'.");
        }
        return values;
    }

    private static string Text(JsonElement root, string name) =>
        root.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString()!
            : throw new InvalidIntentException($"'{name}' is required.");

    private static void Only(JsonElement root, params string[] allowed)
    {
        if (root.ValueKind != JsonValueKind.Object) throw new InvalidIntentException("The request must be an object.");
        foreach (var property in root.EnumerateObject())
            if (!allowed.Contains(property.Name, StringComparer.Ordinal))
                throw new InvalidIntentException($"Unknown property '{property.Name}'.");
    }
}
