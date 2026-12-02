using System.Collections.Concurrent;
using Foundgine.Core.Semantic.IR;
using Foundgine.Extensions.GraphQL.HotChocolate;

namespace Foundgine.CoffeeBeanery.BenchmarkApi;

/// <summary>One root field, parsed and resolved. Nothing here depends on who is calling.</summary>
internal sealed record PreparedQuery(string ResponseKey, GraphQLQueryAdaptation Adaptation, SemanticOperation Operation);

/// <summary>
/// Remembers the parse / resolve / compile work of a request body that was seen before. Authorization and planning are
/// NOT cached: they run for every request. Bounded by the total number of root fields held, because one batched
/// document can be hundreds of times larger than a single query.
/// </summary>
internal sealed class DocumentCache(int maxQueries = 32_768)
{
    private readonly ConcurrentDictionary<string, PreparedQuery[]> _documents = new(StringComparer.Ordinal);
    private readonly Queue<string> _order = new();
    private readonly object _gate = new();
    private int _queryCount; // guarded by _gate

    internal bool TryGet(string body, out PreparedQuery[] queries) => _documents.TryGetValue(body, out queries!);

    internal void Add(string body, PreparedQuery[] queries)
    {
        if (queries.Length > maxQueries) return;
        lock (_gate)
        {
            if (!_documents.TryAdd(body, queries)) return;
            _order.Enqueue(body);
            _queryCount += queries.Length;
            while (_queryCount > maxQueries && _order.TryDequeue(out var oldest))
                if (_documents.TryRemove(oldest, out var removed))
                    _queryCount -= removed.Length;
        }
    }
}
