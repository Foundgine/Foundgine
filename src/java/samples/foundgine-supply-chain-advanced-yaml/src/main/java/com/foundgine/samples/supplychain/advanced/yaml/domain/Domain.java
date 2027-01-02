package com.foundgine.samples.supplychain.advanced.yaml.domain;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Host-owned identifiers, workflow enums and application-specific value records. */
public final class Domain {
    private Domain() {}

    public record CompanyId(int value) {}
    public record BusinessUnitId(int value) {}
    public record WarehouseId(int value) {}
    public record SupplierId(int value) {}
    public record SupplierSiteId(int value) {}
    public record CertificationId(int value) {}
    public record ProductId(int value) {}
    public record PurchaseOrderId(int value) {}
    public record PurchaseOrderLineId(int value) {}
    public record ShipmentId(int value) {}
    public record InventoryLotId(int value) {}
    public record CustomerOrderId(int value) {}
    public record CustomerOrderLineId(int value) {}

    public enum PurchaseOrderStatus {
        OPEN, PARTIALLY_RECEIVED, CANCELLED, CLOSED
    }

    public enum ShipmentStatus {
        PLANNED, IN_TRANSIT, DELAYED, PARTIALLY_RECEIVED, RECEIVED, CANCELLED
    }

    // Application-specific records not represented as shared YAML entities.
    public record Customer(int id, String name, String tenantId) {}
    public record Order(int id, int customerId, String status, BigDecimal totalAmount, LocalDate placedOn) {}
    public record OrderItem(int id, int orderId, int productId, int quantity, BigDecimal unitPrice) {}
    public record OrderAllocation(int orderItemId, int lotId, int quantity) {}
    public record CancellationIdempotencyRecord(String key, String actor, int orderId,
            String requestFingerprint, BigDecimal restoredQuantity, LocalDate cancelledOn) {}
    public record IdempotencyRecord(String key, String actor, int customerId, int orderId,
            String requestFingerprint) {}
    public record Allocation(int orderLineId, int lotId, BigDecimal quantity) {}
    public record ProductionOrder(int id, int productId, BigDecimal quantity, String status) {}
    public record ProductionMaterial(int id, int productionOrderId, int productId, BigDecimal quantity) {}
}
