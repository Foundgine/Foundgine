using Microsoft.Extensions.AI;

namespace Foundgine.Benchmarks.Customer360.Infrastructure;

/// <summary>
/// Sits directly above the provider client, below any agent function-invocation loop, so it sees every real model call.
/// Sums only provider-reported usage; a response without usage marks the whole run as not provider-reported (cost then fails closed).
/// </summary>
public sealed class UsageRecordingChatClient(IChatClient inner) : DelegatingChatClient(inner)
{
    private readonly object gate = new();
    public long InputTokens { get; private set; }
    public long OutputTokens { get; private set; }
    public long CachedInputTokens { get; private set; }
    public long ReasoningTokens { get; private set; }
    public int ModelCalls { get; private set; }
    public bool AllCallsReportedUsage { get; private set; } = true;
    public string? ModelId { get; private set; }

    public void Reset()
    {
        lock (gate)
        {
            InputTokens = OutputTokens = CachedInputTokens = ReasoningTokens = 0;
            ModelCalls = 0; AllCallsReportedUsage = true; ModelId = null;
        }
    }

    public override async Task<ChatResponse> GetResponseAsync(IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default)
    {
        var response = await base.GetResponseAsync(messages, options, cancellationToken).ConfigureAwait(false);
        lock (gate)
        {
            ModelCalls++;
            ModelId ??= response.ModelId;
            if (response.Usage is { InputTokenCount: not null, OutputTokenCount: not null } usage)
            {
                InputTokens += usage.InputTokenCount.Value;
                OutputTokens += usage.OutputTokenCount.Value;
                CachedInputTokens += usage.CachedInputTokenCount ?? 0;
                ReasoningTokens += usage.ReasoningTokenCount ?? 0;
            }
            else AllCallsReportedUsage = false;
        }
        return response;
    }
}
