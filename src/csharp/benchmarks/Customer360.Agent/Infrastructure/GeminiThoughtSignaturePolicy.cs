using System.ClientModel;
using System.ClientModel.Primitives;
using System.Collections.Concurrent;
using System.Text.Json.Nodes;

namespace Foundgine.Benchmarks.Customer360.Infrastructure;

/// <summary>
/// Gemini 3 models attach an opaque thought signature to each tool call
/// (<c>extra_content.google.thought_signature</c> on the OpenAI-compatible endpoint) and reject the next turn with a
/// 400 when it is missing. Standard OpenAI clients drop the field when they rebuild the assistant message, so this
/// pipeline policy remembers it by tool-call id from each response and puts it back into the matching tool call of
/// the next request. Non-streaming only (the MAF arms call RunAsync). It never invents a signature.
/// </summary>
public sealed class GeminiThoughtSignaturePolicy : PipelinePolicy
{
    private readonly ConcurrentDictionary<string, JsonNode> extraByToolCallId = new(StringComparer.Ordinal);

    public override void Process(PipelineMessage message, IReadOnlyList<PipelinePolicy> pipeline, int currentIndex)
    {
        Prepare(message);
        ProcessNext(message, pipeline, currentIndex);
        Capture(message);
    }

    public override async ValueTask ProcessAsync(PipelineMessage message, IReadOnlyList<PipelinePolicy> pipeline, int currentIndex)
    {
        Prepare(message);
        await ProcessNextAsync(message, pipeline, currentIndex).ConfigureAwait(false);
        Capture(message);
    }

    private void Prepare(PipelineMessage message)
    {
        message.BufferResponse = true; // the response body is read in Capture
        if (message.Request.Content is null || extraByToolCallId.IsEmpty) return;

        using var buffer = new MemoryStream();
        message.Request.Content.WriteTo(buffer);
        var root = JsonNode.Parse(buffer.ToArray());
        if (root?["messages"] is not JsonArray messages) return;

        var changed = false;
        foreach (var chatMessage in messages)
        {
            if (chatMessage?["tool_calls"] is not JsonArray calls) continue;
            foreach (var call in calls)
            {
                if (call is null || call["extra_content"] is not null) continue;
                var id = call["id"]?.GetValue<string>();
                if (id is not null && extraByToolCallId.TryGetValue(id, out var extra))
                {
                    call["extra_content"] = extra.DeepClone();
                    changed = true;
                }
            }
        }
        if (changed)
            message.Request.Content = BinaryContent.Create(BinaryData.FromString(root.ToJsonString()));
    }

    private void Capture(PipelineMessage message)
    {
        var response = message.Response;
        if (response is null || response.IsError) return;
        JsonNode? root;
        try { root = JsonNode.Parse(response.Content); }
        catch (Exception) { return; }
        if (root?["choices"] is not JsonArray choices) return;

        foreach (var choice in choices)
        {
            if (choice?["message"]?["tool_calls"] is not JsonArray calls) continue;
            foreach (var call in calls)
            {
                var id = call?["id"]?.GetValue<string>();
                if (id is not null && call!["extra_content"] is { } extra)
                    extraByToolCallId[id] = extra.DeepClone();
            }
        }
    }
}
