using System.Text.Json;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Serialization;
using Foundgine.Runtime;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Shop;

/// <summary>
/// REST over the same model, policy and JWT as GraphQL and MCP. Each route is only a translation into a Foundgine read
/// intent: the row-level rule and field/entity access are enforced by the planner, not in these handlers.
/// Routes (flat rows, same contract as HotChocolate.Shop/Rest.cs):
/// <code>
/// GET /api/customers[?id=]            GET /api/products[?limit=&amp;offset=]
/// GET /api/orders[?customerId=&amp;status=&amp;limit=&amp;offset=]      GET /api/order-lines[?orderId=]   (manager only)
/// </code>
/// </summary>
public static class ShopRest
{
    private static readonly JsonReadIntentAdapter Adapter = new();
    private static readonly string[] CustomerFields = ["Id", "FirstName", "LastName", "Email"];
    private static readonly string[] ProductFields = ["Id", "Sku", "Name", "Price"];
    private static readonly string[] OrderFields = ["Id", "CustomerId", "Status", "Total"];
    private static readonly string[] LineFields = ["Id", "OrderId", "ProductId", "Quantity", "UnitPrice"];

    public static IEndpointRouteBuilder MapShopRest(this IEndpointRouteBuilder app, Func<ExecutionContext> context)
    {
        var api = app.MapGroup("/api").RequireAuthorization();
        api.MapGet("/customers", (HttpContext h, int? id, int? limit, int? offset, CancellationToken ct) =>
            Read(h, context, "Customer", CustomerFields, [Eq("Id", id)], limit, offset, ct));
        api.MapGet("/products", (HttpContext h, int? limit, int? offset, CancellationToken ct) =>
            Read(h, context, "Product", ProductFields, [], limit, offset, ct));
        api.MapGet("/orders", (HttpContext h, int? customerId, string? status, int? limit, int? offset, CancellationToken ct) =>
            Read(h, context, "Order", OrderFields, [Eq("CustomerId", customerId), Eq("Status", status)], limit, offset, ct));
        api.MapGet("/order-lines", (HttpContext h, int? orderId, int? limit, int? offset, CancellationToken ct) =>
            h.User.IsInRole("manager")
                ? Read(h, context, "OrderLine", LineFields, [Eq("OrderId", orderId)], limit, offset, ct)
                : Task.FromResult(Results.Json(new { error = "forbidden" }, statusCode: StatusCodes.Status403Forbidden)));
        return app;
    }

    private static object? Eq<T>(string field, T? value) =>
        value is null ? null : new { kind = "field", field, @operator = "Eq", value };

    private static async Task<IResult> Read(HttpContext http, Func<ExecutionContext> context, string root, string[] fields,
        object?[] filters, int? limit, int? offset, CancellationToken ct)
    {
        var user = http.User;
        if (user.IsInRole("customer") && !int.TryParse(user.FindFirst("customer_id")?.Value, out _))
            return Results.Json(new { error = "A customer_id claim is required for customer operations." }, statusCode: StatusCodes.Status403Forbidden);

        var security = http.RequestServices.GetRequiredService<ISecurityExecutionContextProvider>().GetSecurityExecutionContext();
        if (security is null) return Results.Unauthorized();

        var present = filters.Where(f => f is not null).ToArray();
        object? filter = present.Length switch { 0 => null, 1 => present[0], _ => new { kind = "and", expressions = present } };
        var json = JsonSerializer.Serialize(new
        {
            rootEntity = root, selections = fields.Select(f => new { field = f }), filter, limit, offset
        }, new JsonSerializerOptions { DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull });

        try
        {
            var intent = Adapter.Parse(json) with { Security = security };
            var result = await http.RequestServices.GetRequiredService<IFoundgine>().ExecuteAsync(intent, context(), ct);
            return Results.Ok(result.Rows.Select(r => r.Values));
        }
        catch (SemanticAuthorizationException) { return Results.Json(new { error = "forbidden" }, statusCode: StatusCodes.Status403Forbidden); }
        catch (ArgumentException ex) { return Results.BadRequest(new { error = ex.Message }); }
    }
}
