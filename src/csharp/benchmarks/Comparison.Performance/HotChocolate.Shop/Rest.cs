using HotChocolate.Shop.Data;
using Microsoft.EntityFrameworkCore;

namespace HotChocolate.Shop;

/// <summary>REST over EF Core with the same routes, flat rows and access rules as Foundgine.Shop/ShopRest.cs.</summary>
public static class Rest
{
    public static IEndpointRouteBuilder MapShopRest(this IEndpointRouteBuilder app)
    {
        var api = app.MapGroup("/api").RequireAuthorization();

        api.MapGet("/customers", async (HttpContext h, ShopDbContext db, int? id, int? limit, int? offset, CancellationToken ct) =>
        {
            if (!Access.CanReadShop(h.User)) return Results.Forbid();
            var q = db.Customers.AsNoTracking().OrderBy(c => c.Id).AsQueryable();
            if (Access.CustomerScope(h.User) is { } scope) q = q.Where(c => c.Id == scope);
            if (id is { } cid) q = q.Where(c => c.Id == cid);
            return Results.Ok(await Page(q, limit, offset).Select(c => new { c.Id, c.FirstName, c.LastName, c.Email }).ToListAsync(ct));
        });

        api.MapGet("/products", async (HttpContext h, ShopDbContext db, int? limit, int? offset, CancellationToken ct) =>
        {
            if (!Access.CanReadShop(h.User)) return Results.Forbid();
            var q = db.Products.AsNoTracking().OrderBy(p => p.Id);
            return Results.Ok(await Page(q, limit, offset).Select(p => new { p.Id, p.Sku, Name = p.Title, Price = p.ListPrice }).ToListAsync(ct));
        });

        api.MapGet("/orders", async (HttpContext h, ShopDbContext db, int? customerId, string? status, int? limit, int? offset, CancellationToken ct) =>
        {
            if (!Access.CanReadShop(h.User)) return Results.Forbid();
            var q = db.Orders.AsNoTracking().OrderBy(o => o.Id).AsQueryable();
            if (Access.CustomerScope(h.User) is { } scope) q = q.Where(o => o.CustomerId == scope);
            if (customerId is { } c) q = q.Where(o => o.CustomerId == c);
            if (status is not null) q = q.Where(o => o.Status == status);
            return Results.Ok(await Page(q, limit, offset).Select(o => new { o.Id, o.CustomerId, o.Status, o.Total }).ToListAsync(ct));
        });

        api.MapGet("/order-lines", async (HttpContext h, ShopDbContext db, int? orderId, int? limit, int? offset, CancellationToken ct) =>
        {
            if (!Access.IsManager(h.User)) return Results.Forbid();
            var q = db.OrderLines.AsNoTracking().OrderBy(l => l.Id).AsQueryable();
            if (orderId is { } o) q = q.Where(l => l.OrderId == o);
            return Results.Ok(await Page(q, limit, offset).Select(l => new { l.Id, l.OrderId, l.ProductId, Quantity = l.Qty, l.UnitPrice }).ToListAsync(ct));
        });
        return app;
    }

    private static IQueryable<T> Page<T>(IQueryable<T> q, int? limit, int? offset)
    {
        if (offset is > 0) q = q.Skip(offset.Value);
        return limit is > 0 ? q.Take(limit.Value) : q;
    }
}
