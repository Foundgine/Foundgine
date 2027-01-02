using Foundgine.Core.Execution;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.Providers.Storage.Sql.Mutation.Postgres;
using Foundgine.SupplyChain.Simple.Yaml.Application;
using Foundgine.SupplyChain.Simple.Yaml.Scenarios;
using Microsoft.EntityFrameworkCore;
using Npgsql;

// `dotnet run -- --demo` checks the business scenarios in memory. No database is needed.
if (args.Contains("--demo"))
{
    var results = await BusinessScenarios.RunAsync();
    foreach (var (name, passed, detail) in results) Console.WriteLine($"{(passed ? "PASS" : "FAIL")}  {name}  [{detail}]");
    return results.All(r => r.Passed) ? 0 : 1;
}

var builder = WebApplication.CreateBuilder(args);
var connectionString = builder.Configuration.GetConnectionString("SupplyChain")
    ?? throw new InvalidOperationException("Set ConnectionStrings__SupplyChain.");
var metadata = OpenIntentService.BuildMetadata();

// Reading goes through EF Core; writing goes through the PostgreSQL writer, which enforces row permissions.
builder.Services.AddFoundgineEf(metadata, options => options.UseNpgsql(connectionString), ef => ef.UseEngineProvider());
builder.Services.AddSingleton(sp => new OpenIntentService(
    sp.GetRequiredService<IProviderPlanCompiler>(),
    sp.GetRequiredService<IExecutionProvider>(),
    () =>
    {
        var connection = new NpgsqlConnection(connectionString);
        connection.Open();
        return new WriteSession(new PostgresBatchedMutationExecutionProvider(connection, metadata), connection);
    },
    metadata));

var app = builder.Build();

// DEMO SIGN-IN ONLY. Replace with your identity provider. Tokens come from development configuration.
var callers = app.Configuration.GetSection("DemoCallers").Get<Dictionary<string, DemoCaller>>() ?? [];

app.MapPost("/intent/read", (HttpRequest request, OpenIntentService service, CancellationToken ct) =>
    Handle(request, async (caller, json) => Results.Ok(await service.ReadAsync(caller, json, ct))));
app.MapPost("/intent/write", (HttpRequest request, OpenIntentService service, CancellationToken ct) =>
    Handle(request, async (caller, json) => Results.Ok(new { changed = await service.WriteAsync(caller, json, ct) })));
app.Run();
return 0;

async Task<IResult> Handle(HttpRequest request, Func<Caller, string, Task<IResult>> run)
{
    var header = request.Headers.Authorization.ToString();
    if (!header.StartsWith("Bearer ", StringComparison.Ordinal) || !callers.TryGetValue(header[7..], out var demo))
        return Results.Unauthorized();
    using var reader = new StreamReader(request.Body);
    try
    {
        return await run(new Caller(demo.Subject, demo.Tenant, demo.Role), await reader.ReadToEndAsync());
    }
    catch (UnauthorizedAccessException)
    {
        return Results.StatusCode(StatusCodes.Status403Forbidden);
    }
    catch (Exception e) when (e is InvalidIntentException or ArgumentException or InvalidOperationException
                                  or System.Text.Json.JsonException or System.Data.Common.DbException)
    {
        // Details are logged, not returned: internal messages can reveal the model to a caller.
        app.Logger.LogInformation(e, "Rejected intent");
        return Results.BadRequest(new { error = e is InvalidIntentException ? e.Message : "The request was rejected." });
    }
}

internal sealed record DemoCaller(string Subject, string Tenant, string Role);
