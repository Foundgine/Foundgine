namespace Foundgine.SupplyChain.Advanced.OpenIntent.Domain;

/// <summary>
/// CLR model for the open-intent sample: plain records, no Foundgine attributes and no generated metadata.
/// Aliases, table and column names and relationships are declared fluently in <see cref="OpenIntentModel"/>;
/// each record is both the semantic model and the EF Core entity.
/// </summary>
public sealed record Customer(
    int Id,
    string FirstName,
    string LastName,
    string Email,
    string Phone,
    string ShippingAddress)
{
    public IReadOnlyList<Order> Orders { get; init; } = [];
}

public sealed record Order(
    int Id,
    int CustomerId,
    DateTimeOffset OrderDate,
    string Status,
    decimal TotalAmount)
{
    public Customer Customer { get; init; } = null!;
    public IReadOnlyList<OrderItem> Items { get; init; } = [];
    public IReadOnlyList<Shipment> Shipments { get; init; } = [];
}

public sealed record OrderItem(
    int Id,
    int OrderId,
    int ProductId,
    int Quantity,
    decimal UnitPrice)
{
    public Order Order { get; init; } = null!;
    public Product Product { get; init; } = null!;
}

public sealed record Product(
    int Id,
    string Name,
    string Sku,
    decimal UnitPrice,
    int SupplierId,
    int CategoryId)
{
    public Supplier Supplier { get; init; } = null!;
    public Category Category { get; init; } = null!;
    public Inventory Inventory { get; init; } = null!;
}

public sealed record Supplier(
    int Id,
    string Name,
    string Email,
    string Phone,
    string Address,
    string State,
    decimal TotalOrderValue,
    decimal? NegotiatedCost)
{
    public IReadOnlyList<Product> Products { get; init; } = [];
    public IReadOnlyList<PurchaseOrder> PurchaseOrders { get; init; } = [];
}

public sealed record Category(
    int Id,
    string Name,
    string Description)
{
    public IReadOnlyList<Product> Products { get; init; } = [];
}

public sealed record Inventory(
    int Id,
    int WarehouseId,
    int ProductId,
    int QuantityOnHand,
    int ReorderLevel,
    DateTimeOffset LastUpdated)
{
    public Warehouse Warehouse { get; init; } = null!;
    public Product Product { get; init; } = null!;
}

public sealed record Warehouse(
    int Id,
    string Name,
    string Location,
    int CapacityM3)
{
    public IReadOnlyList<Inventory> Inventory { get; init; } = [];
    public IReadOnlyList<Shipment> Shipments { get; init; } = [];
}

public sealed record Shipment(
    int Id,
    int OrderId,
    int CarrierId,
    int WarehouseId,
    string TrackingNumber,
    DateTimeOffset? ShipmentDate,
    DateOnly? EstimatedDelivery,
    DateOnly? ActualDelivery,
    string Status)
{
    public Order Order { get; init; } = null!;
    public Carrier Carrier { get; init; } = null!;
    public Warehouse Warehouse { get; init; } = null!;
}

public sealed record Carrier(
    int Id,
    string Name,
    string TrackingUrlTemplate,
    string ContactPhone)
{
    public IReadOnlyList<Shipment> Shipments { get; init; } = [];
}

public sealed record PurchaseOrder(
    int Id,
    int SupplierId,
    DateOnly ExpectedDate,
    DateOnly? ReceivedDate,
    string Status)
{
    public Supplier Supplier { get; init; } = null!;
}
