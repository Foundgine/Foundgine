using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;

namespace HotChocolate.Shop.Data;

// The EF entities (*Row) are generated from codegen/input/shop-comparison (target `rows`): the database shape. Never exposed directly through GraphQL, REST or MCP.

public sealed class ShopDbContext(DbContextOptions<ShopDbContext> options) : DbContext(options)
{
    public DbSet<CustomerRow> Customers => Set<CustomerRow>();
    public DbSet<ProductRow> Products => Set<ProductRow>();
    public DbSet<OrderRow> Orders => Set<OrderRow>();
    public DbSet<OrderLineRow> OrderLines => Set<OrderLineRow>();

    // Fluent configuration, one IEntityTypeConfiguration per entity (picked up by assembly scan).
    protected override void OnModelCreating(ModelBuilder mb) => mb.ApplyConfigurationsFromAssembly(typeof(ShopDbContext).Assembly);
}

public sealed class CustomerConfiguration : IEntityTypeConfiguration<CustomerRow>
{
    public void Configure(EntityTypeBuilder<CustomerRow> b)
    {
        b.ToTable("tbl_customer");
        b.HasKey(x => x.Id);
        b.Property(x => x.Id).HasColumnName("cust_id");
        b.Property(x => x.FirstName).HasColumnName("first_nm");
        b.Property(x => x.LastName).HasColumnName("last_nm");
        b.Property(x => x.Email).HasColumnName("email_addr");
    }
}

public sealed class ProductConfiguration : IEntityTypeConfiguration<ProductRow>
{
    public void Configure(EntityTypeBuilder<ProductRow> b)
    {
        b.ToTable("tbl_product");
        b.HasKey(x => x.Id);
        b.Property(x => x.Id).HasColumnName("prod_id");
        b.Property(x => x.Sku).HasColumnName("prod_sku");
        b.Property(x => x.Title).HasColumnName("prod_title");
        b.Property(x => x.ListPrice).HasColumnName("list_price");
    }
}

public sealed class OrderConfiguration : IEntityTypeConfiguration<OrderRow>
{
    public void Configure(EntityTypeBuilder<OrderRow> b)
    {
        b.ToTable("tbl_order");
        b.HasKey(x => x.Id);
        b.Property(x => x.Id).HasColumnName("ord_id");
        b.Property(x => x.CustomerId).HasColumnName("cust_id");
        b.Property(x => x.Status).HasColumnName("ord_status");
        b.Property(x => x.Total).HasColumnName("ord_total");
        b.HasOne(x => x.Customer).WithMany(c => c.Orders).HasForeignKey(x => x.CustomerId);
    }
}

public sealed class OrderLineConfiguration : IEntityTypeConfiguration<OrderLineRow>
{
    public void Configure(EntityTypeBuilder<OrderLineRow> b)
    {
        b.ToTable("tbl_order_line");
        b.HasKey(x => x.Id);
        b.Property(x => x.Id).HasColumnName("line_id");
        b.Property(x => x.OrderId).HasColumnName("ord_id");
        b.Property(x => x.ProductId).HasColumnName("prod_id");
        b.Property(x => x.Qty).HasColumnName("qty");
        b.Property(x => x.UnitPrice).HasColumnName("unit_price");
        b.HasOne<OrderRow>().WithMany(o => o.Lines).HasForeignKey(x => x.OrderId);
        b.HasOne(x => x.Product).WithMany().HasForeignKey(x => x.ProductId);
    }
}
