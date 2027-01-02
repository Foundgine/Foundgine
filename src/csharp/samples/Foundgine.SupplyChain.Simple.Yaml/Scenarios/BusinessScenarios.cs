using Foundgine.Core.Semantic.Metadata;
using Foundgine.Providers.Storage.InMemory;
using Foundgine.SupplyChain.Simple.Yaml.Application;

namespace Foundgine.SupplyChain.Simple.Yaml.Scenarios;

/// <summary>The business scenarios, on in-memory storage (no database). The Java sample runs the same list.</summary>
public static class BusinessScenarios
{
    /// <summary>Why each refused scenario was refused (for diagnostics).</summary>
    public static readonly List<string> Reasons = [];

    private static readonly Caller Sales = new("sam", "acme", "Sales");
    private static readonly Caller Viewer = new("vic", "acme", "Viewer");
    private static readonly Caller Stock = new("wes", "acme", "Warehouse");
    private static readonly Caller Other = new("olga", "globex", "Sales");

    public static async Task<IReadOnlyList<(string Name, bool Passed, string Detail)>> RunAsync()
    {
        var metadata = OpenIntentService.BuildMetadata();
        var data = new InMemoryDataSet();
        Row(metadata, data, "Customer", new() { ["Id"] = 1, ["Name"] = "Aroha", ["Email"] = "a@acme.test", ["TenantId"] = "acme" });
        Row(metadata, data, "Customer", new() { ["Id"] = 2, ["Name"] = "Bruno", ["Email"] = "b@globex.test", ["TenantId"] = "globex" });
        Row(metadata, data, "Order", new() { ["Id"] = 10, ["CustomerId"] = 1, ["Status"] = "Pending", ["Total"] = 0m, ["TenantId"] = "acme" });
        Row(metadata, data, "Order", new() { ["Id"] = 11, ["CustomerId"] = 1, ["Status"] = "Shipped", ["Total"] = 70m, ["TenantId"] = "acme" });
        Row(metadata, data, "Product", new() { ["Id"] = 5, ["Name"] = "Crate", ["Sku"] = "CR-1", ["UnitPrice"] = 5m, ["SupplierId"] = 1, ["CategoryId"] = 1, ["TenantId"] = "acme" });

        Row(metadata, data, "OrderLine", new() { ["Id"] = 9, ["OrderId"] = 11, ["ProductId"] = 5, ["Quantity"] = 14, ["UnitPrice"] = 5m, ["TenantId"] = "acme" });

        var service = new OpenIntentService(new InMemoryCompiler(metadata, data), new InMemoryExecutionProvider(metadata, data),
            () => new WriteSession(new InMemoryMutationExecutionProvider(metadata, data)), metadata);
        var results = new List<(string, bool, string)>();

        async Task Check(string name, Func<Task<string>> run, string expected)
        {
            string actual;
            try { actual = await run(); }
            // Only a deliberate "no" counts as a refusal. Any other error is a failure.
            catch (Exception e) when (e is InvalidIntentException or UnauthorizedAccessException)
            {
                actual = "refused";
                Reasons.Add($"{name}: {e.Message}");
            }
            catch (Exception e) { actual = e.GetType().Name + ": " + e.Message; }
            results.Add((name, actual == expected, actual));
        }

        const string names = """{"rootEntity":"Client","selections":[{"field":"Name"}]}""";
        async Task<string> Read(Caller caller, string json) => string.Join(";",
            (await service.ReadAsync(caller, json)).Select(r => string.Join(",", r.Values)));
        async Task<string> Write(Caller caller, string json) => (await service.WriteAsync(caller, json)).ToString();

        await Check("a business synonym finds customers of my company only", () => Read(Sales, names), "Aroha");
        await Check("the same question from another company", () => Read(Other, names), "Bruno");
        await Check("a question across related objects",
            () => Read(Sales, """{"rootEntity":"Order","selections":[{"field":"Id"},{"relationship":"customer","children":[{"field":"Name"}]}],"filter":{"kind":"field","field":"Status","operator":"Eq","value":"Pending"}}"""), "10,Aroha");
        await Check("a viewer asks for name and email and gets the name only",
            () => Read(Viewer, """{"rootEntity":"Customer","selections":[{"field":"Name"},{"field":"Email"}]}"""), "Aroha");
        await Check("sales places an order",
            () => Write(Sales, """{"entity":"Purchase","kind":"create","set":{"Id":12,"CustomerId":1,"Status":"Pending"}}"""), "1");
        await Check("a viewer cannot place an order",
            () => Write(Viewer, """{"entity":"Order","kind":"create","set":{"Id":13,"CustomerId":1,"Status":"Pending"}}"""), "refused");
        await Check("a request cannot choose the company",
            () => Write(Sales, """{"entity":"Order","kind":"create","set":{"Id":14,"CustomerId":1,"Status":"Pending","TenantId":"globex"}}"""), "refused");
        await Check("an order cannot point at another company's customer",
            () => Write(Sales, """{"entity":"Order","kind":"create","set":{"Id":15,"CustomerId":2,"Status":"Pending"}}"""), "refused");
        await Check("a quantity of zero is rejected",
            () => Write(Sales, """{"entity":"LineItem","kind":"create","set":{"Id":1,"OrderId":10,"ProductId":5,"Quantity":0}}"""), "refused");
        await Check("sales adds an order line",
            () => Write(Sales, """{"entity":"LineItem","kind":"create","set":{"Id":1,"OrderId":10,"ProductId":5,"Quantity":2}}"""), "1");
        const string total = """{"rootEntity":"Order","selections":[{"field":"Total"}],"filter":{"kind":"field","field":"Id","operator":"Eq","value":10}}""";
        await Check("the price comes from the product and the total follows", () => Read(Sales, total), "10");
        await Check("sales changes the quantity",
            () => Write(Sales, """{"entity":"OrderLine","kind":"update","set":{"Quantity":3},"where":{"Id":1}}"""), "1");
        await Check("the total follows the new quantity", () => Read(Sales, total), "15");
        await Check("a caller cannot set a price",
            () => Write(Sales, """{"entity":"OrderLine","kind":"create","set":{"Id":2,"OrderId":10,"ProductId":5,"Quantity":1,"UnitPrice":0.01}}"""), "refused");
        await Check("a caller cannot set a total",
            () => Write(Sales, """{"entity":"Order","kind":"update","set":{"Total":1},"where":{"Id":10}}"""), "refused");
        await Check("no line can be added to a shipped order",
            () => Write(Sales, """{"entity":"OrderLine","kind":"create","set":{"Id":3,"OrderId":11,"ProductId":5,"Quantity":1}}"""), "refused");
        await Check("a shipped order's line cannot be changed",
            () => Write(Sales, """{"entity":"OrderLine","kind":"update","set":{"Quantity":1},"where":{"Id":9}}"""), "refused");
        await Check("a shipped order's line cannot be removed",
            () => Write(Sales, """{"entity":"OrderLine","kind":"delete","where":{"Id":9}}"""), "refused");
        await Check("a shipped order cannot be moved to another customer",
            () => Write(Sales, """{"entity":"Order","kind":"update","set":{"CustomerId":1},"where":{"Id":11}}"""), "0");
        await Check("sales removes the order line",
            () => Write(Sales, """{"entity":"OrderLine","kind":"delete","where":{"Id":1}}"""), "1");
        await Check("permission to create an order is not permission to delete it",
            () => Write(Sales, """{"entity":"Order","kind":"delete","where":{"Id":11}}"""), "refused");
        await Check("permission to update stock is not permission to create it",
            () => Write(Stock, """{"entity":"Inventory","kind":"create","set":{"Id":1,"ProductId":5,"WarehouseId":1,"Quantity":1}}"""), "refused");
        await Check("a delete must say what to delete",
            () => Write(Sales, """{"entity":"OrderLine","kind":"delete"}"""), "refused");
        await Check("status cannot be edited directly",
            () => Write(Sales, """{"entity":"Order","kind":"update","set":{"Status":"Cancelled"},"where":{"Id":11}}"""), "refused");
        await Check("another company cannot cancel my order", () => Write(Other, """{"action":"cancelOrder","orderId":10}"""), "0");
        await Check("a shipped order stays shipped", () => Write(Sales, """{"action":"cancelOrder","orderId":11}"""), "0");
        await Check("a pending order can be cancelled", () => Write(Sales, """{"action":"cancelOrder","orderId":10}"""), "1");
        await Check("the total drops when the line is removed", () => Read(Sales, total), "0");
        await Check("a cancelled order takes no new lines",
            () => Write(Sales, """{"entity":"OrderLine","kind":"create","set":{"Id":4,"OrderId":10,"ProductId":5,"Quantity":1}}"""), "refused");
        return results;
    }

    private static void Row(MetadataRegistry metadata, InMemoryDataSet data, string entity, Dictionary<string, object?> values)
    {
        var meta = metadata.Entities.Single(e => e.Name == entity);
        data.Add(new InMemoryRow(meta.EntityId, values.ToDictionary(v => meta.EffectiveFields.Single(f => f.Name == v.Key).Id, v => v.Value)));
    }
}
