package com.foundgine.samples.supplychain.simple.yaml;

import java.util.Map;

/**
 * The only business logic written by hand: company decisions that a data definition cannot express.
 * Names are the official ones from the YAML, because aliases are resolved before rules run.
 */
public final class BusinessRules {
    static final String PENDING = "Pending";
    static final String CANCELLED = "Cancelled";

    private BusinessRules() {}

    public record Change(String entity, Map<String, Object> set, Map<String, Object> where) {}

    static void check(String entity, String kind, Map<String, Object> values) {
        if (entity.equals("OrderLine") && values.get("Quantity") instanceof Integer quantity && quantity <= 0)
            throw new InvalidIntentException("An order line needs a quantity above zero.");

        // Money comes from the price list, never from the request.
        if (entity.equals("OrderLine") && values.containsKey("UnitPrice"))
            throw new InvalidIntentException("The price comes from the product, not from the request.");
        if (entity.equals("Order") && values.containsKey("Total"))
            throw new InvalidIntentException("The total is worked out from the order lines.");

        if (entity.equals("OrderLine") && kind.equals("create")
                && !(values.containsKey("OrderId") && values.containsKey("ProductId") && values.containsKey("Quantity")))
            throw new InvalidIntentException("A new order line needs an OrderId, a ProductId and a Quantity.");
        if (entity.equals("OrderLine") && kind.equals("update")
                && values.keySet().stream().anyMatch(k -> !k.equals("Quantity")))
            throw new InvalidIntentException("Only the quantity of an order line can change.");

        if (entity.equals("Order") && kind.equals("create") && !PENDING.equals(values.get("Status")))
            throw new InvalidIntentException("A new order starts as Pending.");

        // Any other status change would let a caller walk around the cancellation rule.
        if (entity.equals("Order") && kind.equals("update") && values.containsKey("Status"))
            throw new InvalidIntentException("Order status changes only through a named action, such as cancelOrder.");
    }

    /** Only an order that is still Pending can be cancelled. The condition is part of the write itself. */
    static Change cancelOrder(int orderId) {
        return new Change("Order", Map.of("Status", CANCELLED), Map.of("Id", orderId, "Status", PENDING));
    }
}
