using System.ComponentModel;
using System.Text.Json;
using HotChocolate.Shop.Data;
using Microsoft.EntityFrameworkCore;
using ModelContextProtocol.Server;

namespace HotChocolate.Shop;

/// <summary>
/// MCP over EF Core. Unlike Foundgine's generic intent tool this is hand-written: one tool per root, each repeating the
/// row-level scoping that GraphQL and REST also repeat. Tool results are JSON arrays of the same flat rows REST returns.
/// </summary>
[McpServerToolType]
public sealed class ShopMcpTools(IServiceScopeFactory scopes, IHttpContextAccessor accessor)
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private System.Security.Claims.ClaimsPrincipal User => accessor.HttpContext?.User ?? new();

    [McpServerTool(Name = "query_customers"), Description("Customers visible to the caller. Optional id, limit, offset.")]
    public async Task<string> Customers(int? id = null, int? limit = null, int? offset = null, CancellationToken ct = default)
    {
        Require(Access.CanReadShop(User));
        await using var scope = scopes.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<ShopDbContext>();
        var q = db.Customers.AsNoTracking().OrderBy(c => c.Id).AsQueryable();
        if (Access.CustomerScope(User) is { } s) q = q.Where(c => c.Id == s);
        if (id is { } i) q = q.Where(c => c.Id == i);
        return JsonSerializer.Serialize(await Page(q, limit, offset).Select(c => new { c.Id, c.FirstName, c.LastName, c.Email }).ToListAsync(ct), Json);
    }

    [McpServerTool(Name = "query_products"), Description("Products. Optional limit, offset.")]
    public async Task<string> Products(int? limit = null, int? offset = null, CancellationToken ct = default)
    {
        Require(Access.CanReadShop(User));
        await using var scope = scopes.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<ShopDbContext>();
        var q = db.Products.AsNoTracking().OrderBy(p => p.Id);
        return JsonSerializer.Serialize(await Page(q, limit, offset).Select(p => new { p.Id, p.Sku, Name = p.Title, Price = p.ListPrice }).ToListAsync(ct), Json);
    }

    [McpServerTool(Name = "query_orders"), Description("Orders visible to the caller. Optional customerId, status, limit, offset.")]
    public async Task<string> Orders(int? customerId = null, string? status = null, int? limit = null, int? offset = null, CancellationToken ct = default)
    {
        Require(Access.CanReadShop(User));
        await using var scope = scopes.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<ShopDbContext>();
        var q = db.Orders.AsNoTracking().OrderBy(o => o.Id).AsQueryable();
        if (Access.CustomerScope(User) is { } s) q = q.Where(o => o.CustomerId == s);
        if (customerId is { } c) q = q.Where(o => o.CustomerId == c);
        if (status is not null) q = q.Where(o => o.Status == status);
        return JsonSerializer.Serialize(await Page(q, limit, offset).Select(o => new { o.Id, o.CustomerId, o.Status, o.Total }).ToListAsync(ct), Json);
    }

    [McpServerTool(Name = "query_order_lines"), Description("Order lines (manager only). Optional orderId, limit, offset.")]
    public async Task<string> OrderLines(int? orderId = null, int? limit = null, int? offset = null, CancellationToken ct = default)
    {
        Require(Access.IsManager(User));
        await using var scope = scopes.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<ShopDbContext>();
        var q = db.OrderLines.AsNoTracking().OrderBy(l => l.Id).AsQueryable();
        if (orderId is { } o) q = q.Where(l => l.OrderId == o);
        return JsonSerializer.Serialize(await Page(q, limit, offset).Select(l => new { l.Id, l.OrderId, l.ProductId, Quantity = l.Qty, l.UnitPrice }).ToListAsync(ct), Json);
    }

    private static void Require(bool allowed) { if (!allowed) throw new McpException("forbidden"); }
    private static IQueryable<T> Page<T>(IQueryable<T> q, int? limit, int? offset)
    {
        if (offset is > 0) q = q.Skip(offset.Value);
        return limit is > 0 ? q.Take(limit.Value) : q;
    }
}
