package com.foundgine.samples.comparison.shop;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.comparison.shop.Domain.*;

/**
 * The whole Foundgine declaration in one inline chain: semantics, storage, mapping and relationships. {@code build()}
 * validates it at startup.
 */
public final class ShopModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        // PascalCase field vocabulary for every semantic model.
        model.hasFieldNaming(FieldNaming.PASCAL_CASE);

        model
                // Semantic: relationships between models. Customer.orders also defines Order.customer.
                .semantic(Customer.class, s -> s.hasMany("orders", Order.class).withOne("customer"))
                .semantic(Order.class, s -> s.hasMany("lines", OrderLine.class))
                .semantic(OrderLine.class, s -> s.hasOne("product", Product.class))
                // Persistence: table, key, legacy column names.
                .persistence(Customer.class, p -> {
                    p.toTable("tbl_customer");
                    p.hasKey(Customer::id);
                    p.property(Customer::id).hasColumnName("cust_id");
                    p.property(Customer::firstName).hasColumnName("first_nm");
                    p.property(Customer::lastName).hasColumnName("last_nm");
                    p.property(Customer::email).hasColumnName("email_addr");
                })
                .persistence(Product.class, p -> {
                    p.toTable("tbl_product");
                    p.hasKey(Product::id);
                    p.property(Product::id).hasColumnName("prod_id");
                    p.property(Product::sku).hasColumnName("prod_sku");
                    p.property(Product::name).hasColumnName("prod_title");
                    p.property(Product::price).hasColumnName("list_price");
                })
                .persistence(Order.class, p -> {
                    p.toTable("tbl_order");
                    p.hasKey(Order::id);
                    p.property(Order::id).hasColumnName("ord_id");
                    p.property(Order::customerId).hasColumnName("cust_id");
                    p.property(Order::status).hasColumnName("ord_status");
                    p.property(Order::total).hasColumnName("ord_total");
                })
                .persistence(OrderLine.class, p -> {
                    p.toTable("tbl_order_line");
                    p.hasKey(OrderLine::id);
                    p.property(OrderLine::id).hasColumnName("line_id");
                    p.property(OrderLine::orderId).hasColumnName("ord_id");
                    p.property(OrderLine::productId).hasColumnName("prod_id");
                    p.property(OrderLine::quantity).hasColumnName("qty");
                    p.property(OrderLine::unitPrice).hasColumnName("unit_price");
                })
                // Model == storage type: every member maps to the member of the same name.
                .identityMaps(Customer.class, Product.class, Order.class, OrderLine.class)
                // Relationship -> foreign key. One connection serves both directions of a relationship.
                .connection(c -> {
                    c.hasRelationship(Customer.class, Order.class).using(Customer.class, Order.class)
                            .hasForeignKey(Order::customerId).references(Customer::id);
                    c.hasRelationship(Order.class, OrderLine.class).using(Order.class, OrderLine.class)
                            .hasForeignKey(OrderLine::orderId).references(Order::id);
                    c.hasRelationship(OrderLine.class, Product.class).using(OrderLine.class, Product.class)
                            .hasForeignKeyOnSource(OrderLine::productId).references(Product::id);
                });
    }
}
