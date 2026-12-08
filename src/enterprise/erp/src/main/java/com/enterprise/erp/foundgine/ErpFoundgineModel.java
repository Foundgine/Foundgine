package com.enterprise.erp.foundgine;

import com.enterprise.erp.customer.ErpCustomer;
import com.enterprise.erp.fulfilment.ErpInvoice;
import com.enterprise.erp.fulfilment.ErpPayment;
import com.enterprise.erp.fulfilment.ErpShipment;
import com.enterprise.erp.order.SalesOrder;
import com.enterprise.erp.returns.ErpReturn;
import com.enterprise.erp.security.ErpCaller;
import com.foundgine.core.semantic.configuration.FieldNaming;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.runtime.authorization.FoundgineRoleAuthorizationBuilder;
import java.util.List;

/**
 * The whole Foundgine declaration of the ERP, inline in one place: semantic names and relationships, storage names
 * (mirroring the Flyway migrations, which stay the owner of the real schema), the identity maps (the JPA classes double
 * as the semantic models) and the physical connections. {@link #build()} validates the set and yields the
 * {@code MetadataRegistry} every Foundgine provider (planner, ORM, MCP, GraphQL) reads.
 *
 * <p>Scope: the six single-key entities (customer, order, return, shipment, invoice, payment). Foundgine entities have
 * one key column, so the composite-key tables (erp_products, erp_inventory, sales_order_lines, stock_reservations,
 * erp_return_lines) are not modelled here; the ERP keeps serving them through its own JPA repositories. The keys are
 * not named {@code id}, so the connections are declared rather than inferred.
 *
 * <p>Authorization is declared here too (fluent, read-only): roles grant reads per entity, every read is restricted to
 * the caller's tenant (claim {@code tenant_id} against the entity's {@code tenantId}), relationships follow the entities a
 * role may read, and the internal fields ({@code CorrelationId}, {@code IdempotencyKey}) are admin-only.
 */
public final class ErpFoundgineModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        // Semantic side: entity names, aliases, dimensions, relationships.
        model.semantic(ErpCustomer.class, s -> {
            s.toEntity("Customer");
            s.hasFieldNaming(FieldNaming.PASCAL_CASE);
            s.hasAlias("Account", 90);
            s.hasAlias("Client", 85);
            s.hasDimension(ErpCustomer::getTenantId).as("tenant");
            s.hasDimension(ErpCustomer::getStatus).as("status");
            s.hasDimension(ErpCustomer::getKind).as("kind");
            s.hasMany("orders", SalesOrder.class);
        });
        model.semantic(SalesOrder.class, s -> {
            s.toEntity("SalesOrder");
            s.hasFieldNaming(FieldNaming.PASCAL_CASE);
            s.hasAlias("Order", 95);
            s.hasDimension(SalesOrder::getTenantId).as("tenant");
            s.hasDimension(SalesOrder::getStatus).as("status");
            s.hasOne("customer", ErpCustomer.class);
            s.hasMany("shipments", ErpShipment.class);
            s.hasMany("invoices", ErpInvoice.class);
            s.hasMany("payments", ErpPayment.class);
            s.hasMany("returns", ErpReturn.class);
        });
        model.semantic(ErpReturn.class, s -> {
            s.toEntity("Return");
            s.hasFieldNaming(FieldNaming.PASCAL_CASE);
            s.hasAlias("RMA", 90);
            s.hasDimension(ErpReturn::getTenantId).as("tenant");
            s.hasDimension(ErpReturn::getStatus).as("status");
            s.hasOne("order", SalesOrder.class);
        });
        model.semantic(ErpShipment.class, s -> {
            s.toEntity("Shipment");
            s.hasFieldNaming(FieldNaming.PASCAL_CASE);
            s.hasAlias("Delivery", 85);
            s.hasDimension(ErpShipment::getTenantId).as("tenant");
            s.hasDimension(ErpShipment::getStatus).as("status");
            s.hasDimension(ErpShipment::getCarrier).as("carrier");
            s.hasOne("order", SalesOrder.class);
        });
        model.semantic(ErpInvoice.class, s -> {
            s.toEntity("Invoice");
            s.hasFieldNaming(FieldNaming.PASCAL_CASE);
            s.hasAlias("Bill", 85);
            s.hasDimension(ErpInvoice::getTenantId).as("tenant");
            s.hasDimension(ErpInvoice::getStatus).as("status");
            s.hasOne("order", SalesOrder.class);
            s.hasMany("payments", ErpPayment.class);
        });
        model.semantic(ErpPayment.class, s -> {
            s.toEntity("Payment");
            s.hasFieldNaming(FieldNaming.PASCAL_CASE);
            s.hasDimension(ErpPayment::getTenantId).as("tenant");
            s.hasDimension(ErpPayment::getStatus).as("status");
            s.hasOne("order", SalesOrder.class);
            s.hasOne("invoice", ErpInvoice.class);
        });

        // Storage side: tables, columns, keys, indexes and checks.
        model.persistence(ErpCustomer.class, p -> {
            p.toTable("erp_customers");
            p.hasKey(ErpCustomer::getErpCustomerId);
            p.property(ErpCustomer::getErpCustomerId).hasColumnName("erp_customer_id").hasMaxLength(64).isRequired();
            p.property(ErpCustomer::getTenantId).hasColumnName("tenant_id").hasMaxLength(64).isRequired();
            p.property(ErpCustomer::getCrmCustomerId).hasColumnName("crm_customer_id").isRequired();
            p.property(ErpCustomer::getKind).hasColumnName("kind").hasMaxLength(16).isRequired();
            p.property(ErpCustomer::getName).hasColumnName("name").hasMaxLength(200).isRequired();
            p.property(ErpCustomer::getEmail).hasColumnName("email").hasMaxLength(320).isRequired();
            p.property(ErpCustomer::getPhone).hasColumnName("phone").hasMaxLength(50).isRequired();
            p.property(ErpCustomer::getStatus).hasColumnName("status").hasMaxLength(16).isRequired();
            p.hasUniqueIndex("ux_erp_customers_tenant_crm", ErpCustomer::getTenantId, ErpCustomer::getCrmCustomerId);
            p.hasCheck("ck_erp_customers_kind", "kind IN ('Business', 'Individual')");
            p.hasCheck("ck_erp_customers_status", "status IN ('Active', 'Inactive')");
        });
        model.persistence(SalesOrder.class, p -> {
            p.toTable("sales_orders");
            p.hasKey(SalesOrder::getErpOrderId);
            p.property(SalesOrder::getErpOrderId).hasColumnName("erp_order_id").hasMaxLength(64).isRequired();
            p.property(SalesOrder::getTenantId).hasColumnName("tenant_id").hasMaxLength(64).isRequired();
            p.property(SalesOrder::getCrmQuoteId).hasColumnName("crm_quote_id").isRequired();
            p.property(SalesOrder::getErpCustomerId).hasColumnName("erp_customer_id").hasMaxLength(64).isRequired();
            p.property(SalesOrder::getTotal).hasColumnName("total").hasPrecision(14, 2).isRequired();
            p.property(SalesOrder::getStatus).hasColumnName("status").hasMaxLength(16).isRequired();
            p.property(SalesOrder::getCancelReason).hasColumnName("cancel_reason").hasMaxLength(500).isRequired();
            p.property(SalesOrder::getCorrelationId).hasColumnName("correlation_id").hasMaxLength(64).isRequired();
            p.property(SalesOrder::getUpdatedAt).hasColumnName("updated_at").isRequired();
            p.hasUniqueIndex("ux_sales_orders_tenant_quote", SalesOrder::getTenantId, SalesOrder::getCrmQuoteId);
            p.hasCheck("ck_sales_orders_status", "status IN ('Open', 'Cancelled')");
        });
        model.persistence(ErpReturn.class, p -> {
            p.toTable("erp_returns");
            p.hasKey(ErpReturn::getErpReturnId);
            p.property(ErpReturn::getErpReturnId).hasColumnName("erp_return_id").hasMaxLength(64).isRequired();
            p.property(ErpReturn::getTenantId).hasColumnName("tenant_id").hasMaxLength(64).isRequired();
            p.property(ErpReturn::getCrmReturnId).hasColumnName("crm_return_id").isRequired();
            p.property(ErpReturn::getErpOrderId).hasColumnName("erp_order_id").hasMaxLength(64).isRequired();
            p.property(ErpReturn::getStatus).hasColumnName("status").hasMaxLength(16).isRequired();
            p.property(ErpReturn::getReason).hasColumnName("reason").hasMaxLength(500).isRequired();
            p.property(ErpReturn::getNote).hasColumnName("note").hasMaxLength(500).isRequired();
            p.property(ErpReturn::getCorrelationId).hasColumnName("correlation_id").hasMaxLength(64).isRequired();
            p.property(ErpReturn::getUpdatedAt).hasColumnName("updated_at").isRequired();
            p.hasUniqueIndex("ux_erp_returns_tenant_crm", ErpReturn::getTenantId, ErpReturn::getCrmReturnId);
            p.hasIndex("ix_erp_returns_order", ErpReturn::getTenantId, ErpReturn::getErpOrderId);
            p.hasCheck("ck_erp_returns_status", "status IN ('Authorized', 'Rejected', 'Completed')");
        });
        model.persistence(ErpShipment.class, p -> {
            p.toTable("erp_shipments");
            p.hasKey(ErpShipment::getErpShipmentId);
            p.property(ErpShipment::getErpShipmentId).hasColumnName("erp_shipment_id").hasMaxLength(64).isRequired();
            p.property(ErpShipment::getTenantId).hasColumnName("tenant_id").hasMaxLength(64).isRequired();
            p.property(ErpShipment::getErpOrderId).hasColumnName("erp_order_id").hasMaxLength(64).isRequired();
            p.property(ErpShipment::getStatus).hasColumnName("status").hasMaxLength(16).isRequired();
            p.property(ErpShipment::getCarrier).hasColumnName("carrier").hasMaxLength(120);
            p.property(ErpShipment::getTrackingNumber).hasColumnName("tracking_number").hasMaxLength(120);
            p.property(ErpShipment::getIdempotencyKey).hasColumnName("idempotency_key").hasMaxLength(128);
            p.property(ErpShipment::getVersion).hasColumnName("version").isRequired();
            p.property(ErpShipment::getUpdatedAt).hasColumnName("updated_at").isRequired();
            p.hasIndex("ix_erp_shipments_order", ErpShipment::getTenantId, ErpShipment::getErpOrderId);
            p.hasCheck("ck_erp_shipments_status", "status IN ('Packed','Shipped','InTransit','Delivered','Cancelled')");
            p.hasCheck("ck_erp_shipments_version", "version > 0");
        });
        model.persistence(ErpInvoice.class, p -> {
            p.toTable("erp_invoices");
            p.hasKey(ErpInvoice::getErpInvoiceId);
            p.property(ErpInvoice::getErpInvoiceId).hasColumnName("erp_invoice_id").hasMaxLength(64).isRequired();
            p.property(ErpInvoice::getTenantId).hasColumnName("tenant_id").hasMaxLength(64).isRequired();
            p.property(ErpInvoice::getErpOrderId).hasColumnName("erp_order_id").hasMaxLength(64).isRequired();
            p.property(ErpInvoice::getInvoiceNumber).hasColumnName("invoice_number").hasMaxLength(64).isRequired();
            p.property(ErpInvoice::getTotal).hasColumnName("total").hasPrecision(14, 2).isRequired();
            p.property(ErpInvoice::getStatus).hasColumnName("status").hasMaxLength(16).isRequired();
            p.property(ErpInvoice::getIssuedAt).hasColumnName("issued_at").isRequired();
            p.property(ErpInvoice::getDueAt).hasColumnName("due_at");
            p.property(ErpInvoice::getVersion).hasColumnName("version").isRequired();
            p.property(ErpInvoice::getUpdatedAt).hasColumnName("updated_at").isRequired();
            p.hasUniqueIndex("ux_erp_invoice_tenant_number", ErpInvoice::getTenantId, ErpInvoice::getInvoiceNumber);
            p.hasUniqueIndex("ux_erp_invoice_order", ErpInvoice::getTenantId, ErpInvoice::getErpOrderId);
            p.hasCheck("ck_erp_invoices_status", "status IN ('Issued','PartiallyPaid','Paid','Overdue','Void')");
            p.hasCheck("ck_erp_invoices_total", "total >= 0");
        });
        model.persistence(ErpPayment.class, p -> {
            p.toTable("erp_payments");
            p.hasKey(ErpPayment::getErpPaymentId);
            p.property(ErpPayment::getErpPaymentId).hasColumnName("erp_payment_id").hasMaxLength(64).isRequired();
            p.property(ErpPayment::getTenantId).hasColumnName("tenant_id").hasMaxLength(64).isRequired();
            p.property(ErpPayment::getErpOrderId).hasColumnName("erp_order_id").hasMaxLength(64).isRequired();
            p.property(ErpPayment::getErpInvoiceId).hasColumnName("erp_invoice_id").hasMaxLength(64).isRequired();
            p.property(ErpPayment::getAmount).hasColumnName("amount").hasPrecision(14, 2).isRequired();
            p.property(ErpPayment::getStatus).hasColumnName("status").hasMaxLength(16).isRequired();
            p.property(ErpPayment::getIdempotencyKey).hasColumnName("idempotency_key").hasMaxLength(128);
            p.property(ErpPayment::getVersion).hasColumnName("version").isRequired();
            p.property(ErpPayment::getUpdatedAt).hasColumnName("updated_at").isRequired();
            p.hasIndex("ix_erp_payments_invoice", ErpPayment::getTenantId, ErpPayment::getErpInvoiceId);
            p.hasCheck("ck_erp_payments_status", "status IN ('Received','Reconciled','Reversed')");
            p.hasCheck("ck_erp_payments_amount", "amount > 0");
        });

        // Model == storage type: every member maps to the member of the same name.
        model.identityMaps(ErpCustomer.class, SalesOrder.class, ErpReturn.class, ErpShipment.class, ErpInvoice.class, ErpPayment.class);

        // Physical connections: the foreign keys of the Flyway schema (one connection serves both directions).
        model.connection(c -> {
            c.hasRelationship(ErpCustomer.class, SalesOrder.class)
                    .using(ErpCustomer.class, SalesOrder.class)
                    .hasForeignKey(SalesOrder::getErpCustomerId)
                    .references(ErpCustomer::getErpCustomerId);

            c.hasRelationship(SalesOrder.class, ErpShipment.class)
                    .using(SalesOrder.class, ErpShipment.class)
                    .hasForeignKey(ErpShipment::getErpOrderId)
                    .references(SalesOrder::getErpOrderId);

            c.hasRelationship(SalesOrder.class, ErpInvoice.class)
                    .using(SalesOrder.class, ErpInvoice.class)
                    .hasForeignKey(ErpInvoice::getErpOrderId)
                    .references(SalesOrder::getErpOrderId);

            c.hasRelationship(SalesOrder.class, ErpPayment.class)
                    .using(SalesOrder.class, ErpPayment.class)
                    .hasForeignKey(ErpPayment::getErpOrderId)
                    .references(SalesOrder::getErpOrderId);

            c.hasRelationship(SalesOrder.class, ErpReturn.class)
                    .using(SalesOrder.class, ErpReturn.class)
                    .hasForeignKey(ErpReturn::getErpOrderId)
                    .references(SalesOrder::getErpOrderId);

            c.hasRelationship(ErpInvoice.class, ErpPayment.class)
                    .using(ErpInvoice.class, ErpPayment.class)
                    .hasForeignKey(ErpPayment::getErpInvoiceId)
                    .references(ErpInvoice::getErpInvoiceId);
        });

        // Authorization (read-only; writes stay in the ERP application services, which own their transactions).
        var auth = FoundgineAuthorization.authorization(model, ErpCaller.class)
                .claim(ErpCaller::tenantId, ErpCaller.TENANT_CLAIM);
        grantReads(auth.role("erp-sales"), false, ErpCustomer.class, SalesOrder.class, ErpReturn.class, ErpShipment.class);
        grantReads(auth.role("erp-finance"), false, ErpCustomer.class, SalesOrder.class, ErpInvoice.class, ErpPayment.class);
        grantReads(auth.role("erp-inventory"), false, ErpReturn.class, ErpShipment.class);
        // The orchestration service identity (open-intent stitching): tenant-scoped reads of every mapped entity, with the
        // same internal-field exclusions as a non-admin role. Read-only like every role here.
        grantReads(auth.role("erp-orchestrator"), false, ErpCustomer.class, SalesOrder.class, ErpReturn.class, ErpShipment.class,
                ErpInvoice.class, ErpPayment.class);
        for (String admin : List.of("erp-admin", "enterprise-admin"))
            grantReads(auth.role(admin), true, ErpCustomer.class, SalesOrder.class, ErpReturn.class, ErpShipment.class,
                    ErpInvoice.class, ErpPayment.class);
    }

    private record Relationship(Class<?> source, String name, Class<?> target) {}

    private static final List<Relationship> RELATIONSHIPS = List.of(
            new Relationship(ErpCustomer.class, "orders", SalesOrder.class),
            new Relationship(SalesOrder.class, "customer", ErpCustomer.class),
            new Relationship(SalesOrder.class, "shipments", ErpShipment.class),
            new Relationship(SalesOrder.class, "invoices", ErpInvoice.class),
            new Relationship(SalesOrder.class, "payments", ErpPayment.class),
            new Relationship(SalesOrder.class, "returns", ErpReturn.class),
            new Relationship(ErpReturn.class, "order", SalesOrder.class),
            new Relationship(ErpShipment.class, "order", SalesOrder.class),
            new Relationship(ErpInvoice.class, "order", SalesOrder.class),
            new Relationship(ErpInvoice.class, "payments", ErpPayment.class),
            new Relationship(ErpPayment.class, "order", SalesOrder.class),
            new Relationship(ErpPayment.class, "invoice", ErpInvoice.class));

    /** Tenant-scoped reads of the given entities, the relationships between them, and (non-admin) no internal fields. */
    private static void grantReads(FoundgineRoleAuthorizationBuilder<ErpCaller> role, boolean admin, Class<?>... entities) {
        List<Class<?>> granted = List.of(entities);
        for (Class<?> type : granted) {
            if (type == ErpCustomer.class) role.readWhere(ErpCustomer.class, ErpCaller::tenantId, ErpCustomer::getTenantId);
            else if (type == SalesOrder.class) role.readWhere(SalesOrder.class, ErpCaller::tenantId, SalesOrder::getTenantId);
            else if (type == ErpReturn.class) role.readWhere(ErpReturn.class, ErpCaller::tenantId, ErpReturn::getTenantId);
            else if (type == ErpShipment.class) role.readWhere(ErpShipment.class, ErpCaller::tenantId, ErpShipment::getTenantId);
            else if (type == ErpInvoice.class) role.readWhere(ErpInvoice.class, ErpCaller::tenantId, ErpInvoice::getTenantId);
            else if (type == ErpPayment.class) role.readWhere(ErpPayment.class, ErpCaller::tenantId, ErpPayment::getTenantId);
        }
        for (Relationship r : RELATIONSHIPS)
            if (granted.contains(r.source()) && granted.contains(r.target())) role.relationshipRead(r.source(), r.name());
        if (admin) return;
        if (granted.contains(SalesOrder.class)) role.fields(SalesOrder.class, f -> f.exclude(SalesOrder::getCorrelationId));
        if (granted.contains(ErpReturn.class)) role.fields(ErpReturn.class, f -> f.exclude(ErpReturn::getCorrelationId));
        if (granted.contains(ErpShipment.class)) role.fields(ErpShipment.class, f -> f.exclude(ErpShipment::getIdempotencyKey));
        if (granted.contains(ErpPayment.class)) role.fields(ErpPayment.class, f -> f.exclude(ErpPayment::getIdempotencyKey));
    }
}
