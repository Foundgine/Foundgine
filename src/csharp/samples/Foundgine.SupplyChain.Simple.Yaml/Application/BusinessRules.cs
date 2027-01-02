namespace Foundgine.SupplyChain.Simple.Yaml.Application;

/// <summary>
/// The only business logic written by hand: company decisions that a data definition cannot express.
/// Names are the official ones from the YAML, because aliases are resolved before rules run.
/// </summary>
public static class BusinessRules
{
    public const string Cancelled = "Cancelled";
    public const string Pending = "Pending";

    public static void Check(string entity, string kind, IReadOnlyDictionary<string, object?> values)
    {
        if (entity == "OrderLine" && values.TryGetValue("Quantity", out var quantity) && quantity is int and <= 0)
            throw new InvalidIntentException("An order line needs a quantity above zero.");

        // Money comes from the price list, never from the request.
        if (entity == "OrderLine" && values.ContainsKey("UnitPrice"))
            throw new InvalidIntentException("The price comes from the product, not from the request.");
        if (entity == "Order" && values.ContainsKey("Total"))
            throw new InvalidIntentException("The total is worked out from the order lines.");

        if (entity == "OrderLine" && kind == "create"
            && !(values.ContainsKey("OrderId") && values.ContainsKey("ProductId") && values.ContainsKey("Quantity")))
            throw new InvalidIntentException("A new order line needs an OrderId, a ProductId and a Quantity.");
        if (entity == "OrderLine" && kind == "update" && values.Keys.Any(k => k != "Quantity"))
            throw new InvalidIntentException("Only the quantity of an order line can change.");

        if (entity == "Order" && kind == "create" && !Equals(values.GetValueOrDefault("Status"), Pending))
            throw new InvalidIntentException("A new order starts as Pending.");

        // Any other status change would let a caller walk around the cancellation rule.
        if (entity == "Order" && kind == "update" && values.ContainsKey("Status"))
            throw new InvalidIntentException("Order status changes only through a named action, such as cancelOrder.");
    }

    /// <summary>Only an order that is still Pending can be cancelled. The condition is part of the write itself.</summary>
    public static (string Entity, Dictionary<string, object?> Set, Dictionary<string, object?> Where) CancelOrder(int orderId) =>
        ("Order", new() { ["Status"] = Cancelled }, new() { ["Id"] = orderId, ["Status"] = Pending });
}
