using System.Security.Cryptography;
using System.Text;

namespace Foundgine.Workflow;

/// <summary>
/// What a stitch did, as a hash-chained event log (<c>foundgine.stitch-evidence.v1</c>). A <see cref="StitchSession"/> records
/// one as it runs; the host persists <see cref="ToValue"/> wherever it keeps evidence (workflow history, a table, an audit
/// stream) and <see cref="Verify"/> re-checks a stored copy later.
/// <para>
/// Pure and deterministic: no clock, randomness or I/O, so a replayed workflow rebuilds the same log byte for byte.
/// Timestamps belong to the store, not to the log. The log holds digests, counts and field names, never a row value, a join
/// key or a filter value, so keeping it does not copy tenant data. Each event carries <c>seq</c>, <c>prev</c> (the previous
/// event's <c>hash</c>; 64 zeros for the first) and <c>hash</c> = SHA-256 of the canonical JSON of
/// <c>{seq, type, data, prev}</c>; the document's <c>head</c> is the last hash. The chain proves the integrity of what was
/// recorded, not who recorded it: sign the head, or store it where the writer cannot rewrite it, for that.
/// </para>
/// <para>
/// Event types: <c>planned</c> (first, once), <c>issued</c>, <c>skipped</c> (a child had no parent keys, so no read),
/// <c>answered</c>, <c>failed</c> (the read's activity failed; only its error type is kept), <c>rejected</c> (an answer was refused; the session stays usable) and <c>completed</c> (last; nothing is
/// recorded after it). The Java counterpart is StitchEvidence.java; both run <c>evidenceCases</c> and
/// <c>evidenceVerifyCases</c> of conformance/workflow-stitching.v1.json.
/// </para>
/// </summary>
public sealed class StitchEvidence
{
    public const string Schema = "foundgine.stitch-evidence.v1";
    public static readonly string Genesis = new('0', 64);

    private readonly List<Dictionary<string, object?>> _events = [];
    private bool _completed;

    internal StitchEvidence(WorkflowModel model, ExecutionGraph graph)
    {
        ModelDigest = Digest(WorkflowModelJson.ToValue(model));
        GraphDigest = Digest(GraphValue(graph));
        var nodes = graph.Nodes.Select(n => (object?)new Dictionary<string, object?>
        {
            ["nodeId"] = n.Id,
            ["domain"] = n.Domain,
            ["entity"] = n.Entity.Name,
            ["parentId"] = n.ParentId,
            ["link"] = n.Link?.Name
        }).ToList();
        Append("planned", new Dictionary<string, object?>
        {
            ["modelDigest"] = ModelDigest,
            ["graphDigest"] = GraphDigest,
            ["nodes"] = nodes
        });
    }

    public string ModelDigest { get; }
    public string GraphDigest { get; }

    /// <summary>Hash of the last event: one value that stands for the whole log.</summary>
    public string Head { get; private set; } = Genesis;

    /// <summary><c>completed</c>; else <c>failed</c> (a read's activity failed); else <c>rejected</c> (an answer was refused); else <c>running</c>.</summary>
    public string Status => StatusOf(_events.Select(e => (string)e["type"]!).ToList());

    public IReadOnlyList<IReadOnlyDictionary<string, object?>> Events => _events;

    /// <summary>The document to persist; <see cref="WorkflowJson.Canonical"/> gives its stable text.</summary>
    public Dictionary<string, object?> ToValue() => new()
    {
        ["schema"] = Schema,
        ["modelDigest"] = ModelDigest,
        ["graphDigest"] = GraphDigest,
        ["status"] = Status,
        ["events"] = _events.Select(e => (object?)new Dictionary<string, object?>(e, StringComparer.Ordinal)).ToList(),
        ["head"] = Head
    };

    // ---- recording, called by StitchSession ----

    internal void Issued(DomainRead read, GraphNode node, int boundKeys, int keysDropped, IReadOnlyList<object>? keys) =>
        Append("issued", new Dictionary<string, object?>
        {
            ["nodeId"] = node.Id,
            ["domain"] = node.Domain,
            ["entity"] = node.Entity.Name,
            ["taskQueue"] = read.TaskQueue,
            ["parentId"] = node.ParentId,
            ["link"] = node.Link?.Name,
            ["select"] = read.Select.ToList(),
            ["whereFields"] = read.Where.Select(w => w.Key).ToList(),
            ["boundKeys"] = boundKeys,
            ["keysDropped"] = keysDropped,
            ["keysDigest"] = keys is null ? null : Digest(keys),
            ["intentDigest"] = Digest(read.ToIntent())
        });

    internal void Skipped(GraphNode node) =>
        Append("skipped", new Dictionary<string, object?>
        {
            ["nodeId"] = node.Id,
            ["parentId"] = node.ParentId,
            ["link"] = node.Link!.Name,
            ["reason"] = "no parent keys"
        });

    internal void Answered(DomainRead read, IReadOnlyList<IReadOnlyDictionary<string, object?>> rows, bool truncated) =>
        Append("answered", new Dictionary<string, object?>
        {
            ["nodeId"] = read.NodeId,
            ["rows"] = rows.Count,
            ["take"] = read.Take,
            ["truncated"] = truncated,
            ["rowsDigest"] = Digest(rows)
        });

    internal void Failed(string nodeId, string errorType) =>
        Append("failed", new Dictionary<string, object?> { ["nodeId"] = nodeId, ["errorType"] = errorType });

    /// <summary>The message names nodes, entities and field names only; it never carries a value.</summary>
    internal void Rejected(string? nodeId, string reason)
    {
        if (_completed) return;
        Append("rejected", new Dictionary<string, object?> { ["nodeId"] = nodeId, ["reason"] = reason });
    }

    internal void Completed(StitchedResult result)
    {
        if (_completed) return;
        var value = new Dictionary<string, object?> { ["rows"] = result.Rows, ["truncated"] = result.Truncated };
        Append("completed", new Dictionary<string, object?>
        {
            ["rows"] = result.Rows.Count,
            ["truncated"] = result.Truncated.ToList(),
            ["resultDigest"] = Digest(value)
        });
        _completed = true;
    }

    private void Append(string type, Dictionary<string, object?> data)
    {
        var e = new Dictionary<string, object?>(StringComparer.Ordinal)
        {
            ["seq"] = _events.Count,
            ["type"] = type,
            ["data"] = data,
            ["prev"] = Head
        };
        e["hash"] = EventHash(e);
        Head = (string)e["hash"]!;
        _events.Add(e);
    }

    // ---- verification of a stored document ----

    /// <summary>Every problem found in a stored document, in a stable order; empty when it is intact and well-formed.</summary>
    public static IReadOnlyList<string> Verify(object? document)
    {
        var problems = new List<string>();
        if (document is not IReadOnlyDictionary<string, object?> raw || !Equals(Get(raw, "schema"), Schema))
        {
            problems.Add($"Not a {Schema} document.");
            return problems;
        }
        if (Get(raw, "events") is not IReadOnlyList<object?> events)
        {
            problems.Add("events must be a list.");
            return problems;
        }

        // 1. the chain
        string? prev = Genesis;
        for (var i = 0; i < events.Count; i++)
        {
            if (!IsEvent(events[i], out var e, out _, out _))
            {
                problems.Add($"Event {i}: not an event.");
                prev = null;
                continue;
            }
            var seq = Get(e, "seq");
            if (!IsNumber(seq) || WorkflowJson.Number(seq!) != i.ToString(System.Globalization.CultureInfo.InvariantCulture))
                problems.Add($"Event {i}: seq is {Show(seq)}, expected {i}.");
            if (prev is null || !Equals(prev, Get(e, "prev"))) problems.Add($"Event {i}: prev does not match the previous event's hash.");
            if (!Equals(EventHash(e), Get(e, "hash"))) problems.Add($"Event {i}: hash does not match its content.");
            prev = Get(e, "hash") as string;
        }
        object? last = events.Count == 0 ? Genesis : events[^1] is IReadOnlyDictionary<string, object?> le ? Get(le, "hash") : null;
        if (!Equals(last, Get(raw, "head"))) problems.Add("head does not match the last event.");

        // 2. the lifecycle
        var types = new List<string>();
        var parentOf = new Dictionary<string, string?>(StringComparer.Ordinal);
        var nodeOrder = new List<string>();
        var issued = new HashSet<string>(StringComparer.Ordinal);
        var skipped = new HashSet<string>(StringComparer.Ordinal);
        var answered = new HashSet<string>(StringComparer.Ordinal);
        var failedReads = new HashSet<string>(StringComparer.Ordinal);
        var done = false;
        IReadOnlyDictionary<string, object?>? planned = null;
        for (var i = 0; i < events.Count; i++)
        {
            if (!IsEvent(events[i], out _, out var type, out var data)) continue;
            types.Add(type);
            var at = $"Event {i}: ";
            if (i == 0 && type != "planned") problems.Add("The first event must be 'planned'.");
            if (done) problems.Add(at + "follows 'completed'.");
            var node = Get(data, "nodeId") as string;
            var shown = node ?? "null";
            switch (type)
            {
                case "planned":
                    if (i != 0) { problems.Add(at + "'planned' may only be the first event."); break; }
                    planned = data;
                    if (Get(data, "nodes") is IReadOnlyList<object?> nodes)
                        foreach (var x in nodes)
                            if (x is IReadOnlyDictionary<string, object?> m && Get(m, "nodeId") is string id)
                            {
                                if (!parentOf.ContainsKey(id)) nodeOrder.Add(id);
                                parentOf[id] = Get(m, "parentId") as string;
                            }
                    break;
                case "issued" or "skipped":
                {
                    if (node is null || !parentOf.ContainsKey(node)) { problems.Add(at + $"read {shown} is not in the plan."); break; }
                    if (issued.Contains(node) || skipped.Contains(node)) { problems.Add(at + $"read {node} is {type} twice."); break; }
                    var parent = parentOf[node];
                    if (parent is not null && !answered.Contains(parent) && !skipped.Contains(parent))
                        problems.Add(at + $"read {node} is {type} before its parent {parent} was answered.");
                    (type == "issued" ? issued : skipped).Add(node);
                    break;
                }
                case "answered":
                    if (node is null || !issued.Contains(node)) problems.Add(at + $"{shown} is answered without being issued.");
                    else if (failedReads.Contains(node)) problems.Add(at + $"{node} is answered after it failed.");
                    else if (!answered.Add(node)) problems.Add(at + $"{node} is answered twice.");
                    break;
                case "failed":
                    if (node is null || !issued.Contains(node)) problems.Add(at + $"{shown} failed without being issued.");
                    else if (answered.Contains(node)) problems.Add(at + $"{node} failed after it was answered.");
                    else if (!failedReads.Add(node)) problems.Add(at + $"{node} failed twice.");
                    break;
                case "rejected":
                    break;
                case "completed":
                    if (nodeOrder.Any(id => !answered.Contains(id) && !skipped.Contains(id)))
                        problems.Add(at + "completed before every read was answered.");
                    done = true;
                    break;
                default:
                    problems.Add(at + $"unknown type \"{type}\".");
                    break;
            }
        }
        if (types.Count == 0) problems.Add("The first event must be 'planned'.");
        if (planned is not null)
        {
            if (!Equals(Get(planned, "modelDigest"), Get(raw, "modelDigest"))) problems.Add("modelDigest disagrees with the planned event.");
            if (!Equals(Get(planned, "graphDigest"), Get(raw, "graphDigest"))) problems.Add("graphDigest disagrees with the planned event.");
        }
        var expected = StatusOf(types);
        if (!Equals(expected, Get(raw, "status"))) problems.Add($"status is {Show(Get(raw, "status"))}, expected \"{expected}\".");
        return problems;
    }

    internal static string StatusOf(IReadOnlyList<string> types) =>
        types.Contains("completed") ? "completed" : types.Contains("failed") ? "failed" : types.Contains("rejected") ? "rejected" : "running";

    // ---- digests ----

    /// <summary>The graph as data: what each node reads, filters and joins on.</summary>
    internal static List<object?> GraphValue(ExecutionGraph graph) => graph.Nodes.Select(n => (object?)new Dictionary<string, object?>
    {
        ["id"] = n.Id,
        ["domain"] = n.Domain,
        ["entity"] = n.Entity.Name,
        ["parentId"] = n.ParentId,
        ["link"] = n.Link?.Name,
        ["select"] = n.Select.ToList(),
        ["where"] = n.Where.Select(w => (object?)new Dictionary<string, object?> { ["field"] = w.Key, ["value"] = w.Value }).ToList(),
        ["take"] = n.Take
    }).ToList();

    private static string EventHash(IReadOnlyDictionary<string, object?> e) => Digest(new Dictionary<string, object?>
    {
        ["seq"] = Get(e, "seq"),
        ["type"] = Get(e, "type"),
        ["data"] = Get(e, "data"),
        ["prev"] = Get(e, "prev")
    });

    /// <summary>SHA-256 (lower-case hex) of the canonical JSON of a value.</summary>
    public static string Digest(object? value) =>
        System.Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(WorkflowJson.Canonical(value)))).ToLowerInvariant();

    private static object? Get(IReadOnlyDictionary<string, object?> m, string key) => m.TryGetValue(key, out var v) ? v : null;

    private static bool IsEvent(object? o, out IReadOnlyDictionary<string, object?> e, out string type, out IReadOnlyDictionary<string, object?> data)
    {
        e = null!; type = null!; data = null!;
        if (o is not IReadOnlyDictionary<string, object?> m || Get(m, "type") is not string t || Get(m, "data") is not IReadOnlyDictionary<string, object?> d)
            return false;
        e = m; type = t; data = d;
        return true;
    }

    private static bool IsNumber(object? v) =>
        v is decimal or double or float or int or long or short or byte or sbyte or uint or ulong or ushort;

    private static string Show(object? v) => v is string s ? "\"" + s + "\"" : WorkflowJson.Canonical(v);
}
