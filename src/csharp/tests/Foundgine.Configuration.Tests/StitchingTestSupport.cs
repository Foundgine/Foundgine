using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Runtime;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Configuration.Tests;

/// <summary>Test-only helpers shared by the stitching, HTTP source and end-to-end tests.</summary>
internal static class StitchingTestSupport
{
    public static object? DecodeJson(string json) => ToObject(JsonDocument.Parse(json).RootElement);

    private static object? ToObject(JsonElement element) => element.ValueKind switch
    {
        JsonValueKind.Object => element.EnumerateObject()
            .ToDictionary(x => x.Name, x => ToObject(x.Value), StringComparer.Ordinal),
        JsonValueKind.Array => element.EnumerateArray().Select(ToObject).ToList(),
        JsonValueKind.String => element.GetString(),
        JsonValueKind.Number => element.TryGetInt64(out var l) ? l : element.GetDecimal(),
        JsonValueKind.True => true,
        JsonValueKind.False => false,
        _ => null,
    };

    public static SecurityWarrant Warrant(string id) => new(id, "iss", "sub", "aud", Array.Empty<CapabilityGrant>(),
        SecurityWarrantConstraints.Unrestricted, DateTimeOffset.UtcNow, DateTimeOffset.UtcNow.AddSeconds(60),
        id + "-nonce", "k", null, Array.Empty<byte>());

    public static SecurityExecutionContext Security(string warrantId) => new(Warrant(warrantId), "sub", "aud");

    public static SemanticRequest Request(string entity, SecurityExecutionContext? security) =>
        new(EntityId.Create(entity), Array.Empty<SemanticSelection>(), null, security);

    public static IReadOnlyDictionary<string, object?> Row(params (string Key, object? Value)[] values) =>
        values.ToDictionary(x => x.Key, x => x.Value, StringComparer.Ordinal);

    public static ExecutionResult Result(IEnumerable<IReadOnlyDictionary<string, object?>> rows) =>
        new(rows.Select(x => new ExecutionRow(x)).ToList());
}

/// <summary>Fake per-segment engine: records the requests it saw and returns rows produced by a delegate.</summary>
internal sealed class FakeSegmentExecutor(Func<Task<IEnumerable<IReadOnlyDictionary<string, object?>>>> rows) : IFoundgineExecutor
{
    public List<SemanticRequest> Seen { get; } = new();

    public FakeSegmentExecutor(IEnumerable<IReadOnlyDictionary<string, object?>> fixedRows)
        : this(() => Task.FromResult(fixedRows)) { }

    public async Task<ExecutionResult> ExecuteAsync(SemanticRequest request, ExecutionContext? context = null,
        CancellationToken cancellationToken = default)
    {
        Seen.Add(request);
        return StitchingTestSupport.Result(await rows().ConfigureAwait(false));
    }

    public Task<ExecutionResult> ExecuteAsync(Foundgine.Core.Semantic.Intent.ReadIntent intent,
        ExecutionContext? context = null, CancellationToken cancellationToken = default) =>
        throw new NotSupportedException();
}
