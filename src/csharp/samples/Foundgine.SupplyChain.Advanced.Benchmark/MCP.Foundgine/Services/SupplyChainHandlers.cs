using System.Text.Json;
using SupplyChainBenchmark.Generated.Evidence;
using SupplyChainBenchmark.Generated.Services;

namespace Foundgine.SupplyChain.Advanced.OpenIntent.Services;

// Implementations of the handler interfaces generated from
// codegen/input/supply-chain-benchmark/definitions/services/*.yaml.
//
// Each handler is a thin adapter over SupplyChainService, so actor authorization, uniform error shaping and
// logging stay in one place (SupplyChainService.Run) and behave exactly as before. The adapter only converts the
// typed Evidence request into the service call and the service's untyped result into the typed Evidence result.
//
// `subject` is the actor. `tenantId` is accepted because the generated boundary carries it, but the benchmark's
// write paths are not tenant-scoped, so it is not used.

internal static class HandlerResults
{
    private static readonly JsonSerializerOptions Json = new() { PropertyNameCaseInsensitive = true };

    public static JsonElement ToElement(object result) => JsonSerializer.SerializeToElement(result);

    public static int Int(JsonElement e, string name) => e.GetProperty(name).GetInt32();

    public static string Text(JsonElement e, string name) =>
        e.GetProperty(name).GetString() ?? throw new InvalidOperationException($"'{name}' is null.");

    public static OrderLine[] Lines(IReadOnlyList<object> lines) =>
        lines.Select(x => JsonSerializer.SerializeToElement(x).Deserialize<OrderLine>(Json)
                          ?? throw new ArgumentException("Order line is null.")).ToArray();
}

public sealed class PlaceOrderHandler(SupplyChainService service) : IPlaceOrderHandler
{
    public async Task<PlaceOrderResult> HandleAsync(string subject, string tenantId, PlaceOrderRequest input,
        CancellationToken cancellationToken = default)
    {
        var raw = await service.PlaceOrder(subject, input.CustomerId, HandlerResults.Lines(input.Lines),
            input.IdempotencyKey, cancellationToken);
        var e = HandlerResults.ToElement(raw);
        return new PlaceOrderResult
        {
            OrderId = HandlerResults.Int(e, "orderId"),
            Replay = e.GetProperty("replay").GetBoolean(),
            // A replay returns only the order id, the replay flag and the plan fingerprint.
            Total = e.TryGetProperty("total", out var total) ? total.GetDecimal() : null,
            Plan = HandlerResults.Text(e, "plan"),
            Evidence = e.TryGetProperty("evidence", out var evidence) ? evidence.GetString() : null
        };
    }
}

public sealed class CancelOrderHandler(SupplyChainService service) : ICancelOrderHandler
{
    public async Task<CancelOrderResult> HandleAsync(string subject, string tenantId, CancelOrderRequest input,
        CancellationToken cancellationToken = default)
    {
        var e = HandlerResults.ToElement(
            await service.CancelOrder(subject, input.CustomerId, input.OrderId, cancellationToken));
        return new CancelOrderResult
        {
            OrderId = HandlerResults.Int(e, "orderId"),
            Status = HandlerResults.Text(e, "status"),
            RestoredInventory = e.GetProperty("restoredInventory").GetBoolean()
        };
    }
}

public sealed class UpdateInventoryHandler(SupplyChainService service) : IUpdateInventoryHandler
{
    public async Task<UpdateInventoryResult> HandleAsync(string subject, string tenantId,
        UpdateInventoryRequest input, CancellationToken cancellationToken = default)
    {
        var e = HandlerResults.ToElement(await service.UpdateInventory(subject, input.WarehouseId, input.ProductId,
            input.Quantity, cancellationToken));
        var row = e.GetProperty("result"); // the RETURNING row: inventory_id, quantity_on_hand
        return new UpdateInventoryResult
        {
            WarehouseId = HandlerResults.Int(e, "warehouseId"),
            ProductId = HandlerResults.Int(e, "productId"),
            Quantity = HandlerResults.Int(e, "quantity"),
            InventoryId = HandlerResults.Int(row, "inventory_id"),
            QuantityOnHand = HandlerResults.Int(row, "quantity_on_hand")
        };
    }
}

public sealed class CreateShipmentHandler(SupplyChainService service) : ICreateShipmentHandler
{
    public async Task<CreateShipmentResult> HandleAsync(string subject, string tenantId,
        CreateShipmentRequest input, CancellationToken cancellationToken = default)
    {
        var e = HandlerResults.ToElement(await service.CreateShipment(subject, input.OrderId, input.CarrierId,
            input.WarehouseId, input.TrackingNumber, cancellationToken));
        var shipment = e.GetProperty("shipment"); // the RETURNING row
        return new CreateShipmentResult
        {
            ShipmentId = HandlerResults.Int(shipment, "shipment_id"),
            OrderId = HandlerResults.Int(shipment, "order_id"),
            CarrierId = HandlerResults.Int(shipment, "carrier_id"),
            WarehouseId = HandlerResults.Int(shipment, "warehouse_id"),
            TrackingNumber = HandlerResults.Text(shipment, "tracking_number"),
            ShippingStatus = HandlerResults.Text(shipment, "shipping_status")
        };
    }
}

public sealed class UpdateShipmentHandler(SupplyChainService service) : IUpdateShipmentHandler
{
    public async Task<UpdateShipmentResult> HandleAsync(string subject, string tenantId,
        UpdateShipmentRequest input, CancellationToken cancellationToken = default)
    {
        var e = HandlerResults.ToElement(
            await service.UpdateShipment(subject, input.ShipmentId, input.Status, cancellationToken));
        var shipment = e.GetProperty("shipment"); // the RETURNING row: shipment_id, shipping_status
        return new UpdateShipmentResult
        {
            ShipmentId = HandlerResults.Int(shipment, "shipment_id"),
            ShippingStatus = HandlerResults.Text(shipment, "shipping_status")
        };
    }
}
