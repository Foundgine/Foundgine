using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;

namespace Foundgine.Benchmarks.Customer360.Infrastructure;

/// <summary>Minimal OpenAI-compatible chat-completions client. Usage is provider-reported only.</summary>
public sealed class LocalChatClient(HttpClient http, string endpoint, string model, string? apiKey)
{
    public async Task<ChatCompletion> CompleteAsync(string system, string prompt,
        IReadOnlyList<object>? tools = null, CancellationToken cancellationToken = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, endpoint);
        if (!string.IsNullOrWhiteSpace(apiKey))
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", apiKey);
        var body = new Dictionary<string, object?>
        {
            ["model"] = model,
            ["temperature"] = 0,
            ["messages"] = new[]
            {
                new { role = "system", content = system },
                new { role = "user", content = prompt }
            }
        };
        if (tools is { Count: > 0 }) body["tools"] = tools;
        request.Content = JsonContent.Create(body);
        using var response = await http.SendAsync(request, cancellationToken);
        response.EnsureSuccessStatusCode();
        await using var stream = await response.Content.ReadAsStreamAsync(cancellationToken);
        using var json = await JsonDocument.ParseAsync(stream, cancellationToken: cancellationToken);
        var root = json.RootElement;
        var content = root.GetProperty("choices")[0].GetProperty("message").GetProperty("content").GetString() ?? "";
        if (!root.TryGetProperty("usage", out var usage) ||
            !usage.TryGetProperty("prompt_tokens", out var input) ||
            !usage.TryGetProperty("completion_tokens", out var output))
            throw new InvalidOperationException("The model response omitted provider-reported usage; token estimates are not accepted.");
        var inputTokens = input.GetInt32();
        var outputTokens = output.GetInt32();
        return new ChatCompletion(content, inputTokens, outputTokens, inputTokens + outputTokens);
    }
}

public sealed record ChatCompletion(string Content, int InputTokens, int OutputTokens, int TotalTokens);
