namespace Foundgine.SupplyChain.Advanced.Yaml.Domain;

// Plain domain types: no Foundgine attributes and no Foundgine reference. Semantic
// meaning, storage and the mapping between them are configured in
// Semantics/Configuration and registered by SupplyChainModel.
//
// The entity records (Supplier, Product, PurchaseOrder, ...) are generated from
// codegen/input/supply-chain (target `domain`, models of yaml-only.yaml) and
// linked from codegen/output/supply-chain/targets/domain. This file keeps the
// typed ids, the enums and the event records.

public readonly record struct CompanyId(int Value);

public readonly record struct BusinessUnitId(int Value);

public readonly record struct WarehouseId(int Value);

public readonly record struct SupplierId(int Value);

public readonly record struct SupplierSiteId(int Value);

public readonly record struct CertificationId(int Value);

public readonly record struct ProductId(int Value);

public readonly record struct PurchaseOrderId(int Value);

public readonly record struct PurchaseOrderLineId(int Value);

public readonly record struct ShipmentId(int Value);

public readonly record struct InventoryLotId(int Value);

public readonly record struct CustomerOrderId(int Value);

public readonly record struct CustomerOrderLineId(int Value);

public enum PurchaseOrderStatus
{
    Open,
    PartiallyReceived,
    Cancelled,
    Closed
}

public enum ShipmentStatus
{
    Planned,
    InTransit,
    Delayed,
    PartiallyReceived,
    Received,
    Cancelled
}

// Event entities (recommendation 5): each of these records something that
// happened at a point in time and is never mutated afterward, as opposed to
// the state entities above (Product, Supplier, InventoryLot, ...) whose rows
// are updated in place. The model configuration marks the distinction with
// IsEvent(...) and, where given a member, the column a temporal/"as of"
// query should key on.

public sealed record Allocation(CustomerOrderLineId OrderLineId, InventoryLotId LotId, decimal Quantity);

public sealed record ProductionOrder(int Id, ProductId ProductId, decimal Quantity, string Status);

public sealed record ProductionMaterial(int Id, int ProductionOrderId, ProductId ProductId, decimal Quantity);
