using System.Text.Json;
using Foundgine.Federation;
using Foundgine.Federation.Sync;
using Npgsql;

// Usage: --service crm-api|support-api [--definitions <dir>] [--plan <sync-plan.v1.json>] [--port n]
//        [--jwt-issuer iss --jwt-audience aud --jwks-uri url]
string? Option(string name) => Array.IndexOf(args, name) is var i && i >= 0 && i + 1 < args.Length ? args[i + 1] : null;

var serviceId = Option("--service");
var (domain, defaultPort) = serviceId switch
{
    "crm-api" => ("crm", 4811),
    "support-api" => ("support", 4813),
    _ => throw new ArgumentException("--service must be crm-api or support-api (finance-api is the Java host)."),
};
var definitions = FederationDefinitions.Load(Option("--definitions") ?? "codegen/definitions/Customer360");
var plan = SyncPlan.Load(Option("--plan") ?? "codegen/output/Customer360/sync/sync-plan.v1.json");
var connectionString = FederationCommands.ConnectionString(plan, serviceId!);

var issuer = Option("--jwt-issuer") ?? Environment.GetEnvironmentVariable("FEDERATION_JWT_ISSUER");
var audience = Option("--jwt-audience") ?? Environment.GetEnvironmentVariable("FEDERATION_JWT_AUDIENCE");
var jwks = Option("--jwks-uri") ?? Environment.GetEnvironmentVariable("FEDERATION_JWKS_URI");
ICallerClaimsResolver resolver;
if (issuer is null && audience is null && jwks is null)
{
    Console.WriteLine("WARNING: no JWT settings; accepting only the static development tokens.");
    resolver = DomainEndpoints.ForDevelopmentCallers(definitions);
}
else if (issuer is null || audience is null || jwks is null)
    throw new ArgumentException("--jwt-issuer, --jwt-audience and --jwks-uri must be given together.");
else
    resolver = new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = issuer, Audience = audience, JwksUri = jwks });

var builder = WebApplication.CreateBuilder();
builder.WebHost.UseUrls($"http://localhost:{Option("--port") ?? defaultPort.ToString()}");
var app = builder.Build();

// The tenant and claims come only from the verified credential, never from the request.
IResult Write(HttpRequest request, Func<OwnerStore, string, IResult> action)
{
    var header = request.Headers.Authorization.ToString();
    var caller = resolver.Resolve(header.StartsWith("Bearer ", StringComparison.Ordinal) ? header[7..] : null);
    if (caller.Tenant is null || !caller.Claims.Contains(domain + ".write"))
        return Results.Json(new { error = "access denied" }, statusCode: 403);
    try
    {
        using var connection = new NpgsqlConnection(connectionString);
        connection.Open();
        return action(new OwnerStore(plan, serviceId!, connection, Federation.InstanceId(serviceId!)), caller.Tenant);
    }
    catch (Exception error) when (error is ArgumentException or PlanException or FormatException or OverflowException)
    {
        return Results.Json(new { error = error.Message }, statusCode: 400);
    }
}

app.MapPost("/api/snapshot", (HttpRequest request) =>
    Write(request, (store, tenant) => Results.Ok(new { snapshot = store.Snapshot(tenant: tenant) })));

app.MapPut("/api/{model}", (string model, Dictionary<string, JsonElement> body, HttpRequest request) =>
    Write(request, (store, tenant) =>
    {
        var data = body.ToDictionary(p => p.Key, p => Scalar(p.Value), StringComparer.Ordinal);
        var written = store.Upsert(model, data, request.Headers["X-Correlation-Id"].FirstOrDefault(), tenant);
        return written is null ? Results.NoContent() : Results.Ok(new { eventId = written["id"]!.GetValue<string>() });
    }));

app.MapDelete("/api/{model}/{key}", (string model, string key, HttpRequest request) =>
    Write(request, (store, tenant) =>
    {
        var table = plan.Table(plan.ModelId(plan.Service(serviceId!), model));
        var keys = table["key"].Strings().ToList();
        if (keys.Count != 1) throw new ArgumentException($"{model} has a composite key; delete is not supported by this route.");
        var deleted = store.Delete(model, new Dictionary<string, object?> { [keys[0]] = key },
            request.Headers["X-Correlation-Id"].FirstOrDefault(), tenant);
        return deleted is null ? Results.NotFound() : Results.Ok(new { eventId = deleted["id"]!.GetValue<string>() });
    }));

app.Run();

static object? Scalar(JsonElement value) => value.ValueKind switch
{
    JsonValueKind.Null => null,
    JsonValueKind.String => value.GetString(),
    JsonValueKind.True => true,
    JsonValueKind.False => false,
    JsonValueKind.Number => value.TryGetInt64(out var whole) ? whole : value.GetDecimal(),
    _ => throw new ArgumentException("properties must be scalar values"),
};
