using System.Net.Http.Headers;
using System.Text;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Stitching;

/// <summary>
/// Calls the owner write APIs with the worker's credential. The owner derives the tenant from that credential and refuses the
/// call when it differs from the submitter's, so a worker can never write into another tenant.
/// </summary>
public sealed class HttpStepPort(IReadOnlyDictionary<string, Uri> owners, string token, HttpClient http) : IStepPort
{
    public const string TenantHeader = "X-Foundgine-Tenant";

    public async Task<string> ApplyAsync(string tenant, string mutationId, Step step)
    {
        var body = new JsonObject
        {
            ["mutationId"] = mutationId,
            ["stepId"] = step.Id,
            ["model"] = step.Model,
            ["data"] = JsonNode.Parse(MutationPlanner.CanonicalData(step.Data)),
        };
        var reply = await PostAsync(tenant, step, "/api/mutations/apply", body);
        return reply["eventId"]?.ToString() ?? throw new InvalidOperationException(step.Service + " answered without an eventId");
    }

    public async Task<bool> CompensateAsync(string tenant, string mutationId, Step step)
    {
        var body = new JsonObject { ["mutationId"] = mutationId, ["stepId"] = step.Id };
        var reply = await PostAsync(tenant, step, "/api/mutations/compensate", body);
        return reply["status"]?.ToString() == "compensated";
    }

    private async Task<JsonObject> PostAsync(string tenant, Step step, string path, JsonObject body)
    {
        if (!owners.TryGetValue(step.Service, out var owner))
            throw new StepRejectedException("no endpoint is configured for " + step.Service);
        using var request = new HttpRequestMessage(HttpMethod.Post, new Uri(owner, path));
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        request.Headers.Add(TenantHeader, tenant);
        request.Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json");

        HttpResponseMessage response;
        try
        {
            response = await http.SendAsync(request);
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException)
        {
            throw new InvalidOperationException(step.Service + " is unreachable: " + e.Message, e); // transient: retried by the caller
        }
        using (response)
        {
            var text = await response.Content.ReadAsStringAsync();
            var status = (int)response.StatusCode;
            if (status == 200)
                return JsonNode.Parse(text)?.AsObject() ?? throw new InvalidOperationException(step.Service + " answered an empty body");
            var reason = $"{step.Service} answered HTTP {status} {text}";
            if (status / 100 == 4) throw new StepRejectedException(reason);
            throw new InvalidOperationException(reason); // transient: retried by the caller
        }
    }
}
