using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.OpenIntent.Domain;

namespace Foundgine.SupplyChain.Advanced.OpenIntent;

/// <summary>
/// The open-intent sample's Foundgine model: the single registration point for the semantic model, the persistence
/// model and the model-to-entity maps. <c>new OpenIntentModel().Build()</c> validates the whole set and returns the
/// <c>MetadataRegistry</c> that the EF Core provider, the SQL compiler and the semantic engine consume.
/// Replaces the former attributes, source-generated metadata and ORM maps, and the alias overlay.
/// Entity names default to the record names; each record is both semantic model and EF entity, so
/// <see cref="FoundgineIdentityEntityMap{T}"/> maps it onto itself; the key is the mapped <c>Id</c>; foreign keys come
/// from member names except <c>Product.Inventory</c>. Column names are those of the schema created by
/// <c>Foundgine.SupplyChain.Advanced/Database</c>.
/// </summary>
public sealed class OpenIntentModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        // ---- Semantic: aliases and relationships ----
        model.Semantic<Customer>(s =>
        {
            s.HasAlias("client");
            s.HasAlias("buyer");
            s.Property(x => x.FirstName).HasAlias("given name");
            s.Property(x => x.LastName).HasAlias("family name");
            s.HasRelationship(x => x.Orders).To<Order>();
        });

        model.Semantic<Order>(s =>
        {
            s.HasAlias("purchase");
            s.HasAlias("customer order");
            s.HasRelationship(x => x.Customer).To<Customer>();
            s.HasRelationship(x => x.Items).To<OrderItem>();
            s.HasRelationship(x => x.Shipments).To<Shipment>();
        });

        model.Semantic<OrderItem>(s =>
        {
            s.HasAlias("line item");
            s.HasAlias("order line");
            s.HasRelationship(x => x.Order).To<Order>();
            s.HasRelationship(x => x.Product).To<Product>();
        });

        model.Semantic<Product>(s =>
        {
            s.HasAlias("item");
            s.HasAlias("catalog item");
            s.Property(x => x.Name).HasAlias("product name");
            s.HasRelationship(x => x.Supplier).To<Supplier>();
            s.HasRelationship(x => x.Category).To<Category>();
            s.HasRelationship(x => x.Inventory).To<Inventory>();
        });

        model.Semantic<Supplier>(s =>
        {
            s.HasAlias("vendor", 95);
            s.HasAlias("seller", 90);
            s.Property(x => x.State).HasAlias("region");
            s.HasRelationship(x => x.Products).To<Product>();
            s.HasRelationship(x => x.PurchaseOrders).To<PurchaseOrder>().Named("purchase orders");
        });

        model.Semantic<Category>(s =>
        {
            s.HasAlias("product category");
            s.Property(x => x.Name).HasAlias("category name");
            s.HasRelationship(x => x.Products).To<Product>();
        });

        model.Semantic<Inventory>(s =>
        {
            s.HasAlias("stock");
            s.HasAlias("stock level");
            s.HasRelationship(x => x.Warehouse).To<Warehouse>();
            s.HasRelationship(x => x.Product).To<Product>();
        });

        model.Semantic<Warehouse>(s =>
        {
            s.HasAlias("site");
            s.HasAlias("distribution center");
            s.HasRelationship(x => x.Inventory).To<Inventory>();
            s.HasRelationship(x => x.Shipments).To<Shipment>();
        });

        model.Semantic<Shipment>(s =>
        {
            s.HasAlias("delivery");
            s.HasAlias("dispatch");
            s.HasRelationship(x => x.Order).To<Order>();
            s.HasRelationship(x => x.Carrier).To<Carrier>();
            s.HasRelationship(x => x.Warehouse).To<Warehouse>();
        });

        model.Semantic<Carrier>(s =>
        {
            s.HasAlias("shipper");
            s.HasAlias("delivery carrier");
            s.HasRelationship(x => x.Shipments).To<Shipment>();
        });

        model.Semantic<PurchaseOrder>(s =>
        {
            s.HasAlias("PO", 100);
            s.HasAlias("purchase", 90);
            s.HasAlias("purchase order");
            s.HasRelationship(x => x.Supplier).To<Supplier>();
        });

        // ---- Persistence: tables and columns ----
        model.Persistence<Customer>(p =>
        {
            p.ToTable("customers");
            p.Property(x => x.Id).HasColumnName("customer_id");
            p.Property(x => x.FirstName).HasColumnName("first_name");
            p.Property(x => x.LastName).HasColumnName("last_name");
            p.Property(x => x.Email).HasColumnName("email");
            p.Property(x => x.Phone).HasColumnName("phone");
            p.Property(x => x.ShippingAddress).HasColumnName("shipping_address");
        });

        model.Persistence<Order>(p =>
        {
            p.ToTable("orders");
            p.Property(x => x.Id).HasColumnName("order_id");
            p.Property(x => x.CustomerId).HasColumnName("customer_id");
            p.Property(x => x.OrderDate).HasColumnName("order_date");
            p.Property(x => x.Status).HasColumnName("status");
            p.Property(x => x.TotalAmount).HasColumnName("total_amount");
        });

        model.Persistence<OrderItem>(p =>
        {
            p.ToTable("order_items");
            p.Property(x => x.Id).HasColumnName("order_item_id");
            p.Property(x => x.OrderId).HasColumnName("order_id");
            p.Property(x => x.ProductId).HasColumnName("product_id");
            p.Property(x => x.Quantity).HasColumnName("quantity");
            p.Property(x => x.UnitPrice).HasColumnName("unit_price");
        });

        model.Persistence<Product>(p =>
        {
            p.ToTable("products");
            p.Property(x => x.Id).HasColumnName("product_id");
            p.Property(x => x.Name).HasColumnName("product_name");
            p.Property(x => x.Sku).HasColumnName("sku");
            p.Property(x => x.UnitPrice).HasColumnName("unit_price");
            p.Property(x => x.SupplierId).HasColumnName("supplier_id");
            p.Property(x => x.CategoryId).HasColumnName("category_id");
        });

        model.Persistence<Supplier>(p =>
        {
            p.ToTable("suppliers");
            p.Property(x => x.Id).HasColumnName("supplier_id");
            p.Property(x => x.Name).HasColumnName("supplier_name");
            p.Property(x => x.Email).HasColumnName("email");
            p.Property(x => x.Phone).HasColumnName("phone");
            p.Property(x => x.Address).HasColumnName("address");
            p.Property(x => x.State).HasColumnName("state");
            p.Property(x => x.TotalOrderValue).HasColumnName("total_order_value");
            p.Property(x => x.NegotiatedCost).HasColumnName("negotiated_cost");
        });

        model.Persistence<Category>(p =>
        {
            p.ToTable("categories");
            p.Property(x => x.Id).HasColumnName("category_id");
            p.Property(x => x.Name).HasColumnName("category_name");
            p.Property(x => x.Description).HasColumnName("description");
        });

        model.Persistence<Inventory>(p =>
        {
            p.ToTable("inventory");
            p.Property(x => x.Id).HasColumnName("inventory_id");
            p.Property(x => x.WarehouseId).HasColumnName("warehouse_id");
            p.Property(x => x.ProductId).HasColumnName("product_id");
            p.Property(x => x.QuantityOnHand).HasColumnName("quantity_on_hand");
            p.Property(x => x.ReorderLevel).HasColumnName("reorder_level");
            p.Property(x => x.LastUpdated).HasColumnName("last_updated");
        });

        model.Persistence<Warehouse>(p =>
        {
            p.ToTable("warehouses");
            p.Property(x => x.Id).HasColumnName("warehouse_id");
            p.Property(x => x.Name).HasColumnName("warehouse_name");
            p.Property(x => x.Location).HasColumnName("location");
            p.Property(x => x.CapacityM3).HasColumnName("capacity_m3");
        });

        model.Persistence<Shipment>(p =>
        {
            p.ToTable("shipments");
            p.Property(x => x.Id).HasColumnName("shipment_id");
            p.Property(x => x.OrderId).HasColumnName("order_id");
            p.Property(x => x.CarrierId).HasColumnName("carrier_id");
            p.Property(x => x.WarehouseId).HasColumnName("warehouse_id");
            p.Property(x => x.TrackingNumber).HasColumnName("tracking_number");
            p.Property(x => x.ShipmentDate).HasColumnName("shipment_date");
            p.Property(x => x.EstimatedDelivery).HasColumnName("estimated_delivery");
            p.Property(x => x.ActualDelivery).HasColumnName("actual_delivery");
            p.Property(x => x.Status).HasColumnName("shipping_status");
        });

        model.Persistence<Carrier>(p =>
        {
            p.ToTable("carriers");
            p.Property(x => x.Id).HasColumnName("carrier_id");
            p.Property(x => x.Name).HasColumnName("carrier_name");
            p.Property(x => x.TrackingUrlTemplate).HasColumnName("tracking_url_template");
            p.Property(x => x.ContactPhone).HasColumnName("contact_phone");
        });

        model.Persistence<PurchaseOrder>(p =>
        {
            p.ToTable("purchase_orders");
            p.Property(x => x.Id).HasColumnName("purchase_order_id");
            p.Property(x => x.SupplierId).HasColumnName("supplier_id");
            p.Property(x => x.ExpectedDate).HasColumnName("expected_date");
            p.Property(x => x.ReceivedDate).HasColumnName("received_date");
            p.Property(x => x.Status).HasColumnName("status");
        });

        // ---- Model -> entity: each record maps onto itself ----
        model.Configure<FoundgineIdentityEntityMap<Customer>>();
        model.Configure<FoundgineIdentityEntityMap<Order>>();
        model.Configure<FoundgineIdentityEntityMap<OrderItem>>();
        model.Configure<FoundgineIdentityEntityMap<Product>>();
        model.Configure<FoundgineIdentityEntityMap<Supplier>>();
        model.Configure<FoundgineIdentityEntityMap<Category>>();
        model.Configure<FoundgineIdentityEntityMap<Inventory>>();
        model.Configure<FoundgineIdentityEntityMap<Warehouse>>();
        model.Configure<FoundgineIdentityEntityMap<Shipment>>();
        model.Configure<FoundgineIdentityEntityMap<Carrier>>();
        model.Configure<FoundgineIdentityEntityMap<PurchaseOrder>>();

        // ---- The one foreign key the member names cannot give ----
        model.Configure<ProductInventoryConnection>();
    }

    /// <summary>
    /// <c>Product.Inventory</c> is single-valued but the key lives on <c>Inventory.ProductId</c>; the convention keeps a
    /// single-valued navigation's key on its own side. One connection serves both directions of the pair.
    /// </summary>
    private sealed class ProductInventoryConnection : FoundgineConnectionConfiguration
    {
        public override void Configure(FoundgineConnectionBuilder connections) =>
            connections.HasRelationship<Product, Inventory>()
                .Using<Product, Inventory>()
                .HasForeignKey(i => i.ProductId)
                .References(p => p.Id);
    }
}
