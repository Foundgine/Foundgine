using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;

namespace Foundgine.Federation;

/// <summary>HTTP transport for a remotely hosted domain. The caller's bearer token is forwarded unchanged.</summary>
public sealed class HttpDomainEndpoint : IDomainEndpoint, IDisposable
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private readonly HttpClient client;
    private readonly bool ownsClient;
    private DomainMetadata? metadata;

    public HttpDomainEndpoint(string domain, Uri baseAddress, HttpClient? client = null)
    {
        Domain = string.IsNullOrWhiteSpace(domain) ? throw new ArgumentException("domain is required", nameof(domain)) : domain;
        this.client = client ?? new HttpClient();
        ownsClient = client is null;
        this.client.BaseAddress = baseAddress ?? throw new ArgumentNullException(nameof(baseAddress));
    }

    public string Domain { get; }

    public DomainMetadata Metadata()
    {
        using var response = client.GetAsync("/.well-known/foundgine/federation-domain-metadata").GetAwaiter().GetResult();
        EnsureSuccess(response);
        metadata = response.Content.ReadFromJsonAsync<DomainMetadata>(Json).GetAwaiter().GetResult()
            ?? throw new InvalidOperationException($"{Domain}: empty domain metadata response");
        return metadata;
    }

    public DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken) =>
        Send(capability, new ExecuteRequest(identities, asOf), bearerToken);

    public DomainResponse ExecutePage(string capability, string asOf, string? bearerToken, string? after, int limit) =>
        Send(capability, new ExecuteRequest(null, asOf, after, limit), bearerToken);

    public DomainResponse ExecuteFiltered(string capability, string asOf, string? bearerToken, string? after, int limit,
        IReadOnlyList<FieldFilter> filters) => Send(capability, new ExecuteRequest(null, asOf, after, limit, filters), bearerToken);

    private DomainResponse Send(string capability, ExecuteRequest body, string? bearerToken)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, $"/capabilities/{Uri.EscapeDataString(capability)}/{(body.Filters is null ? "execute" : "query")}")
        { Content = JsonContent.Create(body, options: Json) };
        if (!string.IsNullOrWhiteSpace(bearerToken)) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", bearerToken);
        using var response = client.Send(request);
        if (response.StatusCode == HttpStatusCode.Forbidden)
            throw new DomainAccessDeniedException(ReadError(response));
        EnsureSuccess(response);
        var payload = response.Content.ReadFromJsonAsync<DomainResponseDto>(Json).GetAwaiter().GetResult()
            ?? throw new InvalidOperationException($"{Domain}: empty execution response");
        return new DomainResponse(payload.Domain, payload.Capability, payload.Fingerprint,
            payload.Rows.Select(row => new DomainRow(row.Identity, row.Values.Select(pair => KeyValuePair.Create(pair.Key, (object?)pair.Value)).ToArray())).ToArray()) { Recognised = payload.Recognised };
    }

    private static string ReadError(HttpResponseMessage response) =>
        response.Content.ReadFromJsonAsync<ErrorResponse>(Json).GetAwaiter().GetResult()?.Error ?? "Domain access denied.";

    private static void EnsureSuccess(HttpResponseMessage response)
    {
        if (!response.IsSuccessStatusCode)
            throw new HttpRequestException($"Federation domain returned {(int)response.StatusCode}: {ReadError(response)}", null, response.StatusCode);
    }

    public void Dispose() { if (ownsClient) client.Dispose(); }
    private sealed record ExecuteRequest(IReadOnlyList<string>? Identities, string AsOf, string? After = null, int? Limit = null, IReadOnlyList<FieldFilter>? Filters = null);
    private sealed record DomainResponseDto(string Domain, string Capability, string Fingerprint, IReadOnlyList<DomainRowDto> Rows, IReadOnlyList<string>? Recognised = null);
    private sealed record DomainRowDto(string Identity, IReadOnlyDictionary<string, JsonElement> Values);
    private sealed record ErrorResponse(string Error);
}

/// <summary>Maps the standard domain HTTP contract onto an independently secured in-process domain provider.</summary>
public static class DomainHttpHost
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public static IEndpointRouteBuilder MapFederationDomain(this IEndpointRouteBuilder routes, MemoryDomain provider, ICallerClaimsResolver callerResolver)
    {
        ArgumentNullException.ThrowIfNull(provider);
        ArgumentNullException.ThrowIfNull(callerResolver);
        routes.MapGet(Foundgine.Workflow.IntentDomainMetadataEndpoint.Route, () => Results.Json(FederationDefinitions.Metadata(provider.Definition)));
        routes.MapGet("/.well-known/foundgine/federation-domain-metadata", () => Results.Json(provider.Metadata()));
        Func<string, ExecuteRequest, HttpContext, IResult> run = (capability, request, context) =>
        {
            var token = context.Request.Headers.Authorization.ToString();
            const string prefix = "Bearer ";
            token = token.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) ? token[prefix.Length..].Trim() : "";
            try
            {
                var caller = callerResolver.Resolve(token.Length == 0 ? null : token);
                var response = provider.Execute(capability, request.Identities, request.AsOf, caller, request.After, request.Limit, request.Filters);
                var payload = new DomainResponseDto(response.Domain, response.Capability, response.Fingerprint,
                    response.Rows.Select(row => new DomainRowDto(row.Identity, row.Values.ToDictionary(pair => pair.Key, pair => JsonSerializer.SerializeToElement(pair.Value, Json), StringComparer.Ordinal))).ToArray(), response.Recognised);
                return Results.Json(payload);
            }
            catch (DomainAccessDeniedException e) { return Results.Json(new ErrorResponse(e.Message), statusCode: StatusCodes.Status403Forbidden); }
            catch (ArgumentException e) { return Results.Json(new ErrorResponse(e.Message), statusCode: StatusCodes.Status400BadRequest); }
        };
        routes.MapPost("/capabilities/{capability}/execute", run);
        routes.MapPost("/capabilities/{capability}/query", run);
        return routes;
    }

    public sealed record ExecuteRequest(IReadOnlyList<string>? Identities, string AsOf, string? After = null, int? Limit = null, IReadOnlyList<FieldFilter>? Filters = null);
    private sealed record DomainResponseDto(string Domain, string Capability, string Fingerprint, IReadOnlyList<DomainRowDto> Rows, IReadOnlyList<string>? Recognised = null);
    private sealed record DomainRowDto(string Identity, IReadOnlyDictionary<string, JsonElement> Values);
    private sealed record ErrorResponse(string Error);
}
