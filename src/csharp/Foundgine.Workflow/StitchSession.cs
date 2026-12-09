using System.Text.Json;

namespace Foundgine.Workflow;

/// <summary>One read to send to the domain's task queue. <see cref="ToIntent"/> is the open-intent read grammar both domains accept.</summary>
public sealed record DomainRead(
    string NodeId, string Domain, string TaskQueue, string Entity,
    IReadOnlyList<string> Select, IReadOnlyList<KeyValuePair<string, object>> Where, int Take)
{
    public IReadOnlyDictionary<string, object> ToIntent()
    {
        var intent = new Dictionary<string, object> { ["read"] = Entity, ["select"] = Select.ToArray(), ["take"] = Take };
        if (Where.Count > 0)
        {
            var where = new Dictionary<string, object>();
            foreach (var (field, value) in Where) where[field] = value;
            intent["where"] = where;
        }
        return intent;
    }
}

public sealed record DomainReadResponse(string NodeId, IReadOnlyList<IReadOnlyDictionary<string, object?>> Rows);

/// <summary>Root rows, each carrying its children under the link names; <c>Truncated</c> lists nodes whose read came back full, so rows may be missing.</summary>
public sealed record StitchedResult(
    [property: System.Text.Json.Serialization.JsonPropertyName("rows")] IReadOnlyList<IReadOnlyDictionary<string, object?>> Rows,
    [property: System.Text.Json.Serialization.JsonPropertyName("truncated")] IReadOnlyList<string> Truncated);

/// <summary>
/// Pure and deterministic (no I/O, clock or randomness). The workflow loops: <see cref="Next"/> gives the reads whose parent
/// has answered, the workflow runs them as activities, <see cref="Accept"/> takes each answer, and <see cref="Result"/> joins
/// the rows once every node has answered. A parent key is only ever bound as a whole value into a filter, never into text.
/// </summary>
public sealed class StitchSession(WorkflowModel model, ExecutionGraph graph)
{
    private readonly Dictionary<string, List<IReadOnlyDictionary<string, object?>>> _rows = new(StringComparer.Ordinal);
    private readonly Dictionary<string, DomainRead> _issued = new(StringComparer.Ordinal);
    private readonly List<string> _truncated = [];
    /// <summary>Per node, the number of parent keys a cardinality-ONE read was bound to (absent when keys were dropped or the link is MANY).</summary>
    private readonly Dictionary<string, int> _exactOneKeys = new(StringComparer.Ordinal);
    private readonly HashSet<string> _failed = new(StringComparer.Ordinal);

    /// <summary>The hash-chained log of what this session has done so far; persist <see cref="StitchEvidence.ToValue"/>.</summary>
    public StitchEvidence Evidence { get; } = new(model, graph);

    public bool IsComplete => _rows.Count == graph.Nodes.Count;

    public IReadOnlyList<DomainRead> Next()
    {
        var reads = new List<DomainRead>();
        foreach (var node in graph.Nodes) // parents always precede their children
        {
            if (_rows.ContainsKey(node.Id) || _issued.ContainsKey(node.Id)) continue;
            IReadOnlyList<KeyValuePair<string, object>> where = node.Where;
            int boundKeys = 0, dropped = 0;
            object[]? boundValues = null;
            if (node.ParentId is not null)
            {
                if (!_rows.TryGetValue(node.ParentId, out var parentRows)) continue;
                var distinct = parentRows.Select(r => r[node.Link!.FromField]).Where(v => v is not null).Select(v => v!)
                    .DistinctBy(Normalize).ToArray();
                var keys = distinct.Take(ExecutionGraph.MaxIn).ToArray();
                if (keys.Length == 0) { _rows[node.Id] = []; Evidence.Skipped(node); continue; } // nothing to join: no read
                boundKeys = keys.Length;
                dropped = distinct.Length - keys.Length; // counted, never recorded as values
                boundValues = keys;
                where = [.. node.Where, new KeyValuePair<string, object>(node.Link!.ToField, keys.Length == 1 ? keys[0] : keys)];
            }
            var read = new DomainRead(node.Id, node.Domain, model.Domain(node.Domain).TaskQueue, node.Entity.Name, node.Select, where, node.Take);
            if (node.Link is { Cardinality: Cardinality.One } && dropped == 0) _exactOneKeys[node.Id] = boundKeys;
            _issued[node.Id] = read;
            Evidence.Issued(read, node, boundKeys, dropped, boundValues);
            reads.Add(read);
        }
        return reads;
    }

    public void Accept(DomainRead read, DomainReadResponse response)
    {
        try
        {
            AcceptChecked(read, response);
        }
        catch (StitchingException e)
        {
            Evidence.Rejected(read?.NodeId, e.Message);
            throw;
        }
    }

    private void AcceptChecked(DomainRead read, DomainReadResponse response)
    {
        if (!_issued.TryGetValue(read.NodeId, out var issued) || !ReferenceEquals(issued, read))
            throw new StitchingException($"Read {read.NodeId} was not issued by this session.");
        if (_rows.ContainsKey(read.NodeId)) throw new StitchingException($"Read {read.NodeId} was answered twice.");
        if (_failed.Contains(read.NodeId)) throw new StitchingException($"Read {read.NodeId} failed and cannot be answered.");
        if (!string.Equals(response.NodeId, read.NodeId, StringComparison.Ordinal))
            throw new StitchingException($"Response for {response.NodeId} given to read {read.NodeId}.");
        var what = $"{read.Domain}.{read.Entity} ({read.NodeId})";
        if (response.Rows.Count > read.Take) throw new StitchingException($"{what}: {response.Rows.Count} rows came back for take {read.Take}.");
        foreach (var row in response.Rows)
            foreach (var field in read.Select)
                if (!row.ContainsKey(field)) throw new StitchingException($"{what}: a row lacks the selected field '{field}'.");
        _rows[read.NodeId] = [.. response.Rows];
        // A full read may be missing rows, except a cardinality-ONE read that came back with exactly one row per bound key.
        var full = response.Rows.Count >= read.Take
            && !(_exactOneKeys.TryGetValue(read.NodeId, out var exact) && exact == response.Rows.Count);
        if (full) _truncated.Add(read.NodeId);
        Evidence.Answered(read, response.Rows, full);
    }

    /// <summary>
    /// Records that the host refused an answer before it could reach <see cref="Accept"/> (for example the domain answered
    /// without a rows list) and returns the exception to throw. The session is unchanged apart from the evidence.
    /// </summary>
    public StitchingException RejectAnswer(DomainRead read, string reason)
    {
        Evidence.Rejected(read.NodeId, reason);
        return new StitchingException(reason);
    }

    /// <summary>
    /// Records that a read's activity failed (denied, timed out, retries exhausted). <paramref name="errorType"/> is the
    /// failure's type, such as <c>Unauthorized</c>; never pass its message, which may carry values. The read stays unanswered,
    /// so the stitch cannot complete; the session refuses a later answer for it.
    /// </summary>
    public void ReadFailed(DomainRead read, string errorType)
    {
        if (!_issued.TryGetValue(read.NodeId, out var issued) || !ReferenceEquals(issued, read))
            throw new StitchingException($"Read {read.NodeId} was not issued by this session.");
        if (_rows.ContainsKey(read.NodeId)) throw new StitchingException($"Read {read.NodeId} was already answered.");
        if (!_failed.Add(read.NodeId)) throw new StitchingException($"Read {read.NodeId} already failed.");
        Evidence.Failed(read.NodeId, errorType);
    }

    public StitchedResult Result()
    {
        if (!IsComplete) throw new StitchingException("Not every read has been answered.");
        var root = graph.Root;
        var result = new StitchedResult(_rows[root.Id].Select(r => Assemble(root, r)).ToArray(), _truncated.ToArray());
        Evidence.Completed(result);
        return result;
    }

    private IReadOnlyDictionary<string, object?> Assemble(GraphNode node, IReadOnlyDictionary<string, object?> row)
    {
        var output = new Dictionary<string, object?>(row, StringComparer.Ordinal);
        foreach (var child in graph.ChildrenOf(node.Id))
        {
            var link = child.Link!;
            var parentKey = Normalize(row[link.FromField]);
            output[link.Name] = _rows[child.Id]
                .Where(c => Normalize(c[link.ToField]) == parentKey && parentKey.Length > 0)
                .Select(c => Assemble(child, c)).ToArray();
        }
        return output;
    }

    /// <summary>Equal keys compare equal whichever numeric type or JSON element carried them, and 7, 7.0 and 7.00 are one key (as in the Java stitcher).</summary>
    private static string Normalize(object? value) => value switch
    {
        null => "",
        string s => "s:" + s,
        bool b => "b:" + (b ? "1" : "0"),
        JsonElement { ValueKind: JsonValueKind.String } e => "s:" + e.GetString(),
        JsonElement { ValueKind: JsonValueKind.Number } e => "n:" + WorkflowJson.Number(e.GetDecimal()),
        JsonElement { ValueKind: JsonValueKind.True } => "b:1",
        JsonElement { ValueKind: JsonValueKind.False } => "b:0",
        JsonElement => "",
        int or long or short or byte or sbyte or uint or ulong or ushort or decimal or double or float => "n:" + WorkflowJson.Number(value),
        _ => "o:" + value
    };
}
