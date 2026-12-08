namespace Foundgine.Workflow;

/// <summary>One read of one domain. <c>Select</c> already holds the join fields the stitcher needs.</summary>
public sealed record GraphNode(
    string Id, string Domain, WorkflowEntity Entity, string? ParentId, WorkflowLink? Link,
    IReadOnlyList<string> Select, IReadOnlyList<KeyValuePair<string, object>> Where, int Take);

/// <summary>A validated plan: a tree of reads, parents before children. Pure data, safe in workflow code.</summary>
public sealed class ExecutionGraph
{
    public const int MaxNodes = 8, MaxSelect = 20, MaxWhere = 10, MaxIn = 50, DefaultTake = 100, MaxTake = 200;

    internal ExecutionGraph(IReadOnlyList<GraphNode> nodes) => Nodes = nodes;

    public IReadOnlyList<GraphNode> Nodes { get; }
    public GraphNode Root => Nodes[0];
    public IEnumerable<GraphNode> ChildrenOf(string id) => Nodes.Where(n => string.Equals(n.ParentId, id, StringComparison.Ordinal));
}

public static class WorkflowQueryExtensions
{
    /// <summary>Starts a plan at an entity of a domain: <c>model.From("crm", "Customer").Select("Name").Include("erpCustomer")...Build()</c>.</summary>
    public static GraphBuilder From(this WorkflowModel model, string domain, string entity) => new(model, domain, entity);
}

public sealed class GraphBuilder
{
    private sealed class Draft(string domain, WorkflowEntity entity, int parent, WorkflowLink? link)
    {
        public string Domain { get; } = domain;
        public WorkflowEntity Entity { get; } = entity;
        public int Parent { get; } = parent;
        public WorkflowLink? Link { get; } = link;
        public List<string> Select { get; } = [];
        public List<KeyValuePair<string, object>> Where { get; } = [];
        public int? Take { get; set; }
    }

    private readonly WorkflowModel _model;
    private readonly List<Draft> _drafts = [];
    private int _cursor;

    internal GraphBuilder(WorkflowModel model, string domain, string entity)
    {
        _model = model;
        _drafts.Add(new Draft(domain, model.Entity(domain, entity), -1, null));
    }

    /// <summary>Fields of the current entity to read. Without a call, every readable field is read.</summary>
    public GraphBuilder Select(params string[] fields) { _drafts[_cursor].Select.AddRange(fields); return this; }

    /// <summary>An equality filter, or an IN filter when the value is an array.</summary>
    public GraphBuilder Where(string field, object value)
    {
        _drafts[_cursor].Where.Add(new(field, value ?? throw new StitchingException($"Filter '{field}' has a null value.")));
        return this;
    }

    public GraphBuilder Take(int rows) { _drafts[_cursor].Take = rows; return this; }

    /// <summary>Follows a link from the root entity. The same link twice is the same read.</summary>
    public GraphBuilder Include(string link) { _cursor = 0; return Follow(link); }

    /// <summary>Follows a link from the entity of the last include.</summary>
    public GraphBuilder ThenInclude(string link) => Follow(link);

    private GraphBuilder Follow(string name)
    {
        var parent = _drafts[_cursor];
        var link = _model.Link(parent.Domain, parent.Entity.Name, name);
        var existing = _drafts.FindIndex(d => d.Parent == _cursor && ReferenceEquals(d.Link, link));
        if (existing < 0)
        {
            _drafts.Add(new Draft(link.ToDomain, _model.Entity(link.ToDomain, link.ToEntity), _cursor, link));
            existing = _drafts.Count - 1;
        }
        _cursor = existing;
        return this;
    }

    public ExecutionGraph Build()
    {
        var errors = new List<string>();
        if (_drafts.Count > ExecutionGraph.MaxNodes) errors.Add($"The plan reads {_drafts.Count} entities; the limit is {ExecutionGraph.MaxNodes}.");
        if (_drafts[0].Entity.NestedOnly)
            errors.Add($"{_drafts[0].Domain}.{_drafts[0].Entity.Name} can only be reached through a relationship.");

        var nodes = new List<GraphNode>();
        for (var i = 0; i < _drafts.Count; i++)
        {
            var d = _drafts[i];
            var what = $"{d.Domain}.{d.Entity.Name}";
            if (!d.Entity.Readable) errors.Add($"{what} is not readable by this workflow's role.");

            var select = (d.Select.Count > 0 ? d.Select : d.Entity.Fields.ToList()).ToList();
            if (d.Link is not null) select.Add(d.Link.ToField);
            foreach (var child in _drafts.Where(c => c.Parent == i)) select.Add(child.Link!.FromField);
            select = select.Distinct(StringComparer.Ordinal).ToList();
            foreach (var f in select)
                if (!d.Entity.Fields.Contains(f, StringComparer.Ordinal)) errors.Add($"{what}: field '{f}' is not readable.");
            if (select.Count > ExecutionGraph.MaxSelect) errors.Add($"{what}: select fewer than {ExecutionGraph.MaxSelect + 1} fields.");

            if (d.Where.Count > ExecutionGraph.MaxWhere) errors.Add($"{what}: at most {ExecutionGraph.MaxWhere} filters.");
            foreach (var (field, value) in d.Where)
            {
                if (!d.Entity.Fields.Contains(field, StringComparer.Ordinal)) errors.Add($"{what}: cannot filter on '{field}'.");
                if (string.Equals(field, _model.Domain(d.Domain).TenantField, StringComparison.Ordinal))
                    errors.Add($"{what}: the tenant is fixed by the caller and cannot be filtered.");
                if (value is object[] many && (many.Length < 1 || many.Length > ExecutionGraph.MaxIn))
                    errors.Add($"{what}: a filter list holds 1 to {ExecutionGraph.MaxIn} values.");
            }

            var take = d.Take ?? ExecutionGraph.DefaultTake;
            if (take < 1 || take > ExecutionGraph.MaxTake) errors.Add($"{what}: take must be 1 to {ExecutionGraph.MaxTake}.");

            nodes.Add(new GraphNode($"n{i}", d.Domain, d.Entity, d.Parent < 0 ? null : $"n{d.Parent}", d.Link, select, d.Where.ToArray(), take));
        }

        if (errors.Count > 0)
            throw new StitchingException("The plan is invalid:\n" + string.Join("\n", errors.Select(e => " - " + e)));
        return new ExecutionGraph(nodes);
    }
}
