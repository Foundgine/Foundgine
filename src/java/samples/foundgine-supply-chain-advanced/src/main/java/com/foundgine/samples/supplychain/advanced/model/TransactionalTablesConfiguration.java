package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;

/**
 * The transactional PostgreSQL tables of the Advanced V1 database: persistence-only declarations (no semantic model or
 * entity map), because these row types intentionally do not reuse the similarly named semantic CustomerOrder /
 * PurchaseOrder / Supplier concepts. Names and columns follow db/migration/V1__supply_chain_advanced.sql exactly.
 * {@link AdvancedPhysicalSchemaModel} projects the same declarations for migration generation.
 */
final class TransactionalTablesConfiguration {
    private TransactionalTablesConfiguration() {}

    /** Registers every transactional table. */
    static FoundgineModelRegistrar configureTransactionalTables(FoundgineModelRegistrar model) {
        return model
                .persistence(AdvancedPersistenceRows.CustomerRow.class, TransactionalTablesConfiguration::customerRowStorage)
                .persistence(AdvancedPersistenceRows.OrderRow.class, TransactionalTablesConfiguration::orderRowStorage)
                .persistence(AdvancedPersistenceRows.OrderItemRow.class, TransactionalTablesConfiguration::orderItemRowStorage)
                .persistence(AdvancedPersistenceRows.OrderAllocationRow.class, TransactionalTablesConfiguration::orderAllocationRowStorage)
                .persistence(AdvancedPersistenceRows.IdempotencyRow.class, TransactionalTablesConfiguration::idempotencyRowStorage)
                .persistence(AdvancedPersistenceRows.CancellationIdempotencyRow.class, TransactionalTablesConfiguration::cancellationIdempotencyRowStorage)
                .persistence(AdvancedPersistenceRows.SupplierRow.class, TransactionalTablesConfiguration::supplierRowStorage)
                .persistence(AdvancedPersistenceRows.PurchaseOrderRow.class, TransactionalTablesConfiguration::purchaseOrderRowStorage);
    }

    static void customerRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.CustomerRow> p) {
        p.toTable("customers");
        p.hasKey(AdvancedPersistenceRows.CustomerRow::customerId);
        p.property(AdvancedPersistenceRows.CustomerRow::customerId).hasColumnName("customer_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.CustomerRow::customerName).hasColumnName("customer_name").hasMaxLength(120).isRequired();
        p.property(AdvancedPersistenceRows.CustomerRow::tenantId).hasColumnName("tenant_id").hasMaxLength(80).isRequired();
    }

    static void orderRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.OrderRow> p) {
        p.toTable("orders");
        p.hasKey(AdvancedPersistenceRows.OrderRow::orderId);
        p.property(AdvancedPersistenceRows.OrderRow::orderId).hasColumnName("order_id").hasColumnType("integer").isIdentityAlways().isRequired();
        p.property(AdvancedPersistenceRows.OrderRow::customerId).hasColumnName("customer_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.OrderRow::status).hasColumnName("status").hasMaxLength(30).isRequired();
        p.property(AdvancedPersistenceRows.OrderRow::totalAmount).hasColumnName("total_amount").hasPrecision(18, 2).isRequired();
        p.property(AdvancedPersistenceRows.OrderRow::placedOn).hasColumnName("placed_on").hasColumnType("date").isRequired();
        p.hasIndex("ix_orders_customer_status", AdvancedPersistenceRows.OrderRow::customerId, AdvancedPersistenceRows.OrderRow::status);
        p.hasForeignKey("fk_orders_customer", "customers", "customer_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.OrderRow::customerId);
        p.hasCheck("ck_orders_status", "status IN ('Pending','Cancelled','Processing','Shipped','Delivered')");
    }

    static void orderItemRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.OrderItemRow> p) {
        p.toTable("order_items");
        p.hasKey(AdvancedPersistenceRows.OrderItemRow::orderItemId);
        p.property(AdvancedPersistenceRows.OrderItemRow::orderItemId).hasColumnName("order_item_id").hasColumnType("integer").isIdentityAlways().isRequired();
        p.property(AdvancedPersistenceRows.OrderItemRow::orderId).hasColumnName("order_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.OrderItemRow::productId).hasColumnName("product_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.OrderItemRow::quantity).hasColumnName("quantity").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.OrderItemRow::unitPrice).hasColumnName("unit_price").hasPrecision(18, 2).isRequired();
        p.hasForeignKey("fk_order_items_order", "orders", "order_id", "CASCADE", "NO_ACTION", AdvancedPersistenceRows.OrderItemRow::orderId);
        p.hasForeignKey("fk_order_items_product", "products", "product_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.OrderItemRow::productId);
        p.hasCheck("ck_order_items_quantity", "quantity > 0");
    }

    static void orderAllocationRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.OrderAllocationRow> p) {
        p.toTable("order_allocations");
        p.hasKey(AdvancedPersistenceRows.OrderAllocationRow::orderItemId);
        p.property(AdvancedPersistenceRows.OrderAllocationRow::orderItemId).hasColumnName("order_item_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.OrderAllocationRow::lotId).hasColumnName("lot_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.OrderAllocationRow::quantity).hasColumnName("quantity").hasColumnType("integer").isRequired();
        p.hasForeignKey("fk_order_allocations_order_item", "order_items", "order_item_id", "CASCADE", "NO_ACTION", AdvancedPersistenceRows.OrderAllocationRow::orderItemId);
        p.hasForeignKey("fk_order_allocations_lot", "inventory_lots", "lot_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.OrderAllocationRow::lotId);
        p.hasCheck("ck_order_allocations_quantity", "quantity > 0");
    }

    static void idempotencyRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.IdempotencyRow> p) {
        p.toTable("supply_chain_idempotency");
        p.hasKey(AdvancedPersistenceRows.IdempotencyRow::idempotencyKey);
        p.property(AdvancedPersistenceRows.IdempotencyRow::idempotencyKey).hasColumnName("idempotency_key").hasMaxLength(200).isRequired();
        p.property(AdvancedPersistenceRows.IdempotencyRow::actor).hasColumnName("actor").hasMaxLength(200).isRequired();
        p.property(AdvancedPersistenceRows.IdempotencyRow::customerId).hasColumnName("customer_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.IdempotencyRow::orderId).hasColumnName("order_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.IdempotencyRow::requestFingerprint).hasColumnName("request_fingerprint").hasColumnType("char(64)").isRequired();
        p.property(AdvancedPersistenceRows.IdempotencyRow::createdAt).hasColumnName("created_at").hasColumnType("timestamptz").hasDefault("CURRENT_TIMESTAMP").isRequired();
        p.hasForeignKey("fk_supply_chain_idempotency_customer", "customers", "customer_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.IdempotencyRow::customerId);
        p.hasForeignKey("fk_supply_chain_idempotency_order", "orders", "order_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.IdempotencyRow::orderId);
    }

    static void cancellationIdempotencyRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.CancellationIdempotencyRow> p) {
        p.toTable("supply_chain_cancellation_idempotency");
        p.hasKey(AdvancedPersistenceRows.CancellationIdempotencyRow::idempotencyKey);
        p.property(AdvancedPersistenceRows.CancellationIdempotencyRow::idempotencyKey).hasColumnName("idempotency_key").hasMaxLength(200).isRequired();
        p.property(AdvancedPersistenceRows.CancellationIdempotencyRow::actor).hasColumnName("actor").hasMaxLength(200).isRequired();
        p.property(AdvancedPersistenceRows.CancellationIdempotencyRow::orderId).hasColumnName("order_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.CancellationIdempotencyRow::requestFingerprint).hasColumnName("request_fingerprint").hasColumnType("char(64)").isRequired();
        p.property(AdvancedPersistenceRows.CancellationIdempotencyRow::restoredQuantity).hasColumnName("restored_quantity").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.CancellationIdempotencyRow::cancelledOn).hasColumnName("cancelled_on").hasColumnType("date").isRequired();
        p.hasForeignKey("fk_supply_chain_cancellation_order", "orders", "order_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.CancellationIdempotencyRow::orderId);
    }

    static void supplierRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.SupplierRow> p) {
        p.toTable("suppliers");
        p.hasKey(AdvancedPersistenceRows.SupplierRow::supplierId);
        p.property(AdvancedPersistenceRows.SupplierRow::supplierId).hasColumnName("supplier_id").hasColumnType("integer").isIdentityAlways().isRequired();
        p.property(AdvancedPersistenceRows.SupplierRow::supplierName).hasColumnName("supplier_name").hasMaxLength(100).isRequired();
        p.property(AdvancedPersistenceRows.SupplierRow::state).hasColumnName("state").hasMaxLength(2);
        p.property(AdvancedPersistenceRows.SupplierRow::totalOrderValue).hasColumnName("total_order_value").hasPrecision(14, 2).hasDefault("0").isRequired();
        p.property(AdvancedPersistenceRows.SupplierRow::negotiatedCost).hasColumnName("negotiated_cost").hasPrecision(14, 2);
        p.hasUniqueIndex("suppliers_supplier_name_key", AdvancedPersistenceRows.SupplierRow::supplierName);
        p.hasExtension("pg_trgm");
        p.hasIndexUsing("ix_suppliers_name_trgm", "gin", "gin_trgm_ops", AdvancedPersistenceRows.SupplierRow::supplierName);
    }

    static void purchaseOrderRowStorage(FoundginePersistenceBuilder<AdvancedPersistenceRows.PurchaseOrderRow> p) {
        p.toTable("purchase_orders");
        p.hasKey(AdvancedPersistenceRows.PurchaseOrderRow::purchaseOrderId);
        p.property(AdvancedPersistenceRows.PurchaseOrderRow::purchaseOrderId).hasColumnName("purchase_order_id").hasColumnType("integer").isIdentityAlways().isRequired();
        p.property(AdvancedPersistenceRows.PurchaseOrderRow::supplierId).hasColumnName("supplier_id").hasColumnType("integer").isRequired();
        p.property(AdvancedPersistenceRows.PurchaseOrderRow::expectedDate).hasColumnName("expected_date").hasColumnType("date").isRequired();
        p.property(AdvancedPersistenceRows.PurchaseOrderRow::receivedDate).hasColumnName("received_date").hasColumnType("date");
        p.property(AdvancedPersistenceRows.PurchaseOrderRow::status).hasColumnName("status").hasMaxLength(20).hasDefault("'Open'").isRequired();
        p.hasIndex("ix_purchase_orders_supplier", AdvancedPersistenceRows.PurchaseOrderRow::supplierId);
        p.hasForeignKey("fk_purchase_orders_supplier", "suppliers", "supplier_id", "NO_ACTION", "NO_ACTION", AdvancedPersistenceRows.PurchaseOrderRow::supplierId);
        p.hasCheck("ck_purchase_orders_status", "status IN ('Open','Received','Cancelled')");
    }
}
