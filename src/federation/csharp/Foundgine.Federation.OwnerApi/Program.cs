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
var definitions = FederationDefinitions.Load(Option("--definitions") ?? "codegen/input/Customer360/definitions");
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
resolver = new TenantAdmissionResolver(resolver, definitions.AdmitsTenant);

var builder = WebApplication.CreateBuilder();
builder.WebHost.UseUrls($"http://localhost:{Option("--port") ?? defaultPort.ToString()}");
var app = builder.Build();

// The tenant and claims come only from the verified credential, never from the request.
IResult Guard(HttpRequest request, Func<NpgsqlConnection, string, IResult> action)
{
    var header = request.Headers.Authorization.ToString();
    var caller = resolver.Resolve(header.StartsWith("Bearer ", StringComparison.Ordinal) ? header[7..] : null);
    if (caller.Tenant is null || !caller.Claims.Contains(domain + ".write"))
        return Results.Json(new { error = "access denied" }, statusCode: 403);
    try
    {
        using var connection = new NpgsqlConnection(connectionString);
        connection.Open();
        return action(connection, caller.Tenant);
    }
    catch (MutationStore.Conflict error)
    {
        return Results.Json(new { error = error.Message }, statusCode: 409);
    }
    catch (Exception error) when (error is ArgumentException or PlanException or FormatException or OverflowException)
    {
        return Results.Json(new { error = error.Message }, statusCode: 400);
    }
}

IResult Write(HttpRequest request, Func<OwnerStore, string, IResult> action) =>
    Guard(request, (connection, tenant) => action(new OwnerStore(plan, serviceId!, connection, Federation.InstanceId(serviceId!)), tenant));

app.MapPost("/api/snapshot", (HttpRequest request) =>
    Write(request, (store, tenant) => Results.Ok(new { snapshot = store.Snapshot(tenant: tenant) })));

// Saga steps: the saga worker states whose behalf it acts on; its own credential must be for that tenant.
app.MapPost("/api/mutations/{action}", (string action, JsonElement body, HttpRequest request) =>
    Guard(request, (connection, tenant) =>
    {
        if (request.Headers["X-Foundgine-Tenant"].FirstOrDefault() != tenant)
            return Results.Json(new { error = "credential is not for the requested tenant" }, statusCode: 403);
        if (body.ValueKind != JsonValueKind.Object) throw new ArgumentException("body must be a JSON object");
        var mutationId = Text(body, "mutationId");
        var stepId = Text(body, "stepId");
        var store = new MutationStore(plan, serviceId!, connection, Federation.InstanceId(serviceId!));
        switch (action)
        {
            case "apply":
                if (!body.TryGetProperty("data", out var data) || data.ValueKind != JsonValueKind.Object)
                    throw new ArgumentException("data must be a JSON object");
                var applied = store.Apply(mutationId, stepId, Text(body, "model"),
                    data.EnumerateObject().ToDictionary(p => p.Name, p => Scalar(p.Value), StringComparer.Ordinal), tenant);
                return Results.Ok(new { status = "applied", eventId = applied.EventId, version = applied.Version });
            case "compensate":
                return Results.Ok(new { status = store.Compensate(mutationId, stepId, tenant) ? "compensated" : "nothing_to_compensate" });
            default:
                return Results.Json(new { error = "unknown route" }, statusCode: 404);
        }
    }));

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

static string Text(JsonElement body, string name) =>
    body.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString()! : throw new ArgumentException($"{name} must be a string");

static object? Scalar(JsonElement value) => value.ValueKind switch
{
    JsonValueKind.Null => null,
    JsonValueKind.String => value.GetString(),
    JsonValueKind.True => true,
    JsonValueKind.False => false,
    JsonValueKind.Number => value.TryGetInt64(out var whole) ? whole : value.GetDecimal(),
    _ => throw new ArgumentException("properties must be scalar values"),
};
