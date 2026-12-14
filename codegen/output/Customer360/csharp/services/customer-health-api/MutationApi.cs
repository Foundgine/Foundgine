using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Stitching;

/// <summary>Starts a planned mutation durably and reports it. The Temporal implementation is <see cref="TemporalMutationRunner"/>.</summary>
public interface IMutationRunner
{
    /// <summary>A second start of the same (tenant, mutationId) does not run again. False when it was started with other content.</summary>
    Task<bool> StartAsync(string tenant, MutationPlanner.Prepared prepared);

    /// <summary><c>{status: RUNNING}</c> or the saga result; null when this tenant has no such mutation.</summary>
    Task<Dictionary<string, object?>?> StatusAsync(string tenant, string mutationId);
}

/// <summary>
/// The one mutation endpoint: <c>POST /api/mutations</c> takes any declared mutation by name or intent, and
/// <c>GET /api/mutations/{id}</c> reports it. Tenant and claims come only from the verified credential.
/// </summary>
public sealed class MutationApi : IDisposable
{
    private const int MaxBody = 256 * 1024;

    private readonly record struct Reply(int Status, JsonNode Body);

    private readonly HttpListener listener = new();
    private readonly MutationPlan plan;
    private readonly ICallerClaimsResolver callers;
    private readonly IMutationRunner runner;
    private Task loop = Task.CompletedTask;

    private MutationApi(MutationPlan plan, ICallerClaimsResolver callers, IMutationRunner runner)
    {
        this.plan = plan;
        this.callers = callers;
        this.runner = runner;
    }

    public static MutationApi Start(int port, MutationPlan plan, ICallerClaimsResolver callers, IMutationRunner runner)
    {
        var api = new MutationApi(plan, callers, runner);
        api.listener.Prefixes.Add($"http://localhost:{port}/");
        api.listener.Start();
        api.loop = Task.Run(api.AcceptAsync);
        return api;
    }

    private async Task AcceptAsync()
    {
        while (listener.IsListening)
        {
            HttpListenerContext context;
            try
            {
                context = await listener.GetContextAsync();
            }
            catch (Exception e) when (e is HttpListenerException or ObjectDisposedException or InvalidOperationException)
            {
                break; // the listener was stopped
            }
            _ = Task.Run(() => HandleAsync(context));
        }
    }

    private async Task HandleAsync(HttpListenerContext context)
    {
        var response = context.Response;
        try
        {
            Reply reply;
            try
            {
                reply = await RouteAsync(context.Request);
            }
            catch (Exception error) when (error is ArgumentException or JsonException)
            {
                reply = Error(400, error.Message);
            }
            catch (Exception error)
            {
                Console.Error.WriteLine("mutations: " + error);
                reply = Error(503, "mutation service unavailable; retry with the same mutationId");
            }
            var bytes = Encoding.UTF8.GetBytes(reply.Body.ToJsonString());
            response.StatusCode = reply.Status;
            response.ContentType = "application/json";
            response.ContentLength64 = bytes.Length;
            await response.OutputStream.WriteAsync(bytes);
        }
        catch (Exception e) when (e is HttpListenerException or IOException or ObjectDisposedException)
        {
            // the caller went away
        }
        finally
        {
            response.Close();
        }
    }

    private static Reply Error(int status, string message) => new(status, new JsonObject { ["error"] = message });

    private async Task<Reply> RouteAsync(HttpListenerRequest request)
    {
        var header = request.Headers["Authorization"];
        var caller = callers.Resolve(header is not null && header.StartsWith("Bearer ", StringComparison.Ordinal) ? header[7..] : null);
        if (caller.Tenant is null) return Error(403, "access denied");
        var path = request.Url?.AbsolutePath ?? "/";
        const string Prefix = "/api/mutations/";

        if (request.HttpMethod == "GET" && path.StartsWith(Prefix, StringComparison.Ordinal))
        {
            var status = await runner.StatusAsync(caller.Tenant, path[Prefix.Length..]);
            return status is null ? Error(404, "not found") : new Reply(200, JsonSerializer.SerializeToNode(status)!);
        }
        if (request.HttpMethod != "POST" || path != "/api/mutations") return Error(404, "unknown route");

        var text = await ReadBodyAsync(request);
        if (text is null) return Error(413, "body too large");
        var body = JsonNode.Parse(text) as JsonObject ?? throw new ArgumentException("body must be a JSON object");

        var prepared = MutationPlanner.Prepare(plan, body, caller.Claims);
        if (!prepared.Planned)
        {
            var code = prepared.Status switch { "DENIED" => 403, "INVALID" => 400, _ => 422 };
            return new Reply(code, new JsonObject { ["status"] = prepared.Status, ["error"] = prepared.Message });
        }
        if (!await runner.StartAsync(caller.Tenant, prepared))
            return Error(409, "mutationId was already used for a different request");
        return new Reply(202, new JsonObject { ["mutationId"] = prepared.MutationId, ["mutation"] = prepared.Mutation, ["status"] = "ACCEPTED" });
    }

    /// <summary>The body as text, or null when it is larger than the limit.</summary>
    private static async Task<string?> ReadBodyAsync(HttpListenerRequest request)
    {
        if (request.ContentLength64 > MaxBody) return null;
        using var buffer = new MemoryStream();
        var chunk = new byte[8192];
        int read;
        while ((read = await request.InputStream.ReadAsync(chunk)) > 0)
        {
            buffer.Write(chunk, 0, read);
            if (buffer.Length > MaxBody) return null;
        }
        return Encoding.UTF8.GetString(buffer.ToArray());
    }

    public void Dispose()
    {
        listener.Close();
        loop.Wait(TimeSpan.FromSeconds(5));
    }
}
