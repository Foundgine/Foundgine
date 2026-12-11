namespace Foundgine.Workflow;

public sealed class StitchingException(string message) : Exception(message);

/// <summary>
/// Domains plus the links that join them. Immutable and deterministic, so a workflow can build it from compiled-in
/// metadata and replay sees what the first execution saw. Every problem found is reported together.
/// </summary>
public sealed class WorkflowModel
{
    private readonly Dictionary<string, WorkflowDomainMetadata> _domains;
    private readonly Dictionary<(string Domain, string Entity), WorkflowEntity> _entities = new();
    private readonly Dictionary<(string Domain, string Entity, string Name), WorkflowLink> _links = new();

    private WorkflowModel(IReadOnlyList<WorkflowDomainMetadata> domains, IReadOnlyList<WorkflowLink> declared, IReadOnlyList<WorkflowLink> links)
    {
        Domains = domains;
        DeclaredLinks = declared;
        Links = links;
        _domains = domains.ToDictionary(d => d.Domain, StringComparer.Ordinal);
        foreach (var d in domains)
            foreach (var e in d.Entities)
                _entities[(d.Domain, e.Name)] = e;
        foreach (var l in links) _links[(l.FromDomain, l.FromEntity, l.Name)] = l;
    }

    public IReadOnlyList<WorkflowDomainMetadata> Domains { get; }

    /// <summary>Declared links plus the links derived from relationships with known join fields.</summary>
    public IReadOnlyList<WorkflowLink> Links { get; }

    /// <summary>Only the links passed to <see cref="Compose"/>; composing <see cref="Domains"/> with these gives this model again.</summary>
    public IReadOnlyList<WorkflowLink> DeclaredLinks { get; }

    public WorkflowDomainMetadata Domain(string name) =>
        _domains.TryGetValue(name, out var d) ? d : throw new StitchingException($"Unknown domain '{name}'.");

    public WorkflowEntity Entity(string domain, string entity) =>
        _entities.TryGetValue((domain, entity), out var e) ? e : throw new StitchingException($"Unknown entity '{domain}.{entity}'.");

    /// <summary>The link named <paramref name="name"/> that starts at the entity.</summary>
    public WorkflowLink Link(string domain, string entity, string name) =>
        _links.TryGetValue((domain, entity, name), out var l)
            ? l
            : throw new StitchingException($"'{domain}.{entity}' has no link '{name}'.");

    public static WorkflowModel Compose(IReadOnlyList<WorkflowDomainMetadata> domains, IReadOnlyList<WorkflowLink> links)
    {
        ArgumentNullException.ThrowIfNull(domains);
        ArgumentNullException.ThrowIfNull(links);
        var errors = new List<string>();

        // A relationship with known join fields is a link inside its domain, so plans follow both the same way.
        var all = links.Concat(domains.SelectMany(d => d.Entities.SelectMany(e => e.Relationships
            .Where(r => r.SourceField is not null && r.TargetField is not null)
            .Select(r => new WorkflowLink(r.Name, d.Domain, e.Name, r.SourceField!, d.Domain, r.Target, r.TargetField!, r.Cardinality))))).ToArray();

        foreach (var g in domains.GroupBy(d => d.Domain, StringComparer.Ordinal).Where(g => g.Count() > 1))
            errors.Add($"Domain '{g.Key}' is registered more than once.");
        var byDomain = domains.GroupBy(d => d.Domain, StringComparer.Ordinal).ToDictionary(g => g.Key, g => g.First(), StringComparer.Ordinal);

        foreach (var d in domains)
        {
            foreach (var g in d.Entities.GroupBy(e => e.Name, StringComparer.Ordinal).Where(g => g.Count() > 1))
                errors.Add($"{d.Domain}.{g.Key} is declared more than once.");
            foreach (var e in d.Entities)
            {
                // A non-readable entity publishes no fields, so only readable entities have a key to check.
                if (e.Readable && !e.Fields.Contains(e.Key, StringComparer.Ordinal) && !e.InternalFields.Contains(e.Key, StringComparer.Ordinal))
                    errors.Add($"{d.Domain}.{e.Name}: key '{e.Key}' is not one of its fields.");
                foreach (var s in e.Scopes)
                    if (!e.Fields.Contains(s.Field, StringComparer.Ordinal) && !e.InternalFields.Contains(s.Field, StringComparer.Ordinal))
                        errors.Add($"{d.Domain}.{e.Name}: claim scope '{s.Claim}' names unknown field '{s.Field}'.");
            }
        }

        foreach (var g in all.GroupBy(l => (l.FromDomain, l.FromEntity, l.Name)).Where(g => g.Count() > 1))
            errors.Add($"Link '{g.Key.Name}' starts at {g.Key.FromDomain}.{g.Key.FromEntity} more than once.");

        foreach (var l in all)
        {
            CheckEnd(errors, byDomain, l.Name, l.FromDomain, l.FromEntity, l.FromField);
            CheckEnd(errors, byDomain, l.Name, l.ToDomain, l.ToEntity, l.ToField);
        }

        if (errors.Count > 0)
            throw new StitchingException("The workflow model is invalid:\n" + string.Join("\n", errors.Select(e => " - " + e)));
        return new WorkflowModel(domains, links, all);
    }

    /// <summary>Compiles a semantic-composition concept into the same fluent graph consumed by StitchSession.
    /// The subject key is supplied by the trusted caller; fragment fields, filters, limits and relationship paths
    /// come from the generated composition contract.</summary>
    public ExecutionGraph Build(WorkflowConceptDefinition concept, object subjectValue)
    {
        ArgumentNullException.ThrowIfNull(concept);
        ArgumentNullException.ThrowIfNull(subjectValue);
        if (concept.Fragments.Count == 0) throw new StitchingException($"Concept '{concept.Name}' has no fragments.");
        var first = concept.Fragments[0];
        if (first.Domain != concept.SubjectDomain || first.Entity != concept.SubjectEntity || first.After.Count != 0 || first.Link is not null)
            throw new StitchingException($"Concept '{concept.Name}' must begin with its subject fragment.");

        var builder = this.From(concept.SubjectDomain, concept.SubjectEntity);
        var paths = new Dictionary<string, IReadOnlyList<string>>(StringComparer.Ordinal);
        foreach (var fragment in concept.Fragments)
        {
            IReadOnlyList<string> path;
            if (fragment.After.Count == 0)
            {
                if (paths.Count != 0 || fragment.Id != first.Id)
                    throw new StitchingException($"Concept '{concept.Name}' has more than one root fragment.");
                path = Array.Empty<string>();
                builder.Where(concept.SelectedBy, subjectValue);
            }
            else
            {
                if (fragment.After.Count != 1 || fragment.Link is null || !paths.TryGetValue(fragment.After[0], out var parentPath))
                    throw new StitchingException($"Concept '{concept.Name}' fragment '{fragment.Id}' needs one earlier parent and a link.");
                path = parentPath.Append(fragment.Link!).ToArray();
                if (path.Count == 0) throw new StitchingException($"Concept '{concept.Name}' fragment '{fragment.Id}' has an empty path.");
                builder.Include(path[0]);
                foreach (var link in path.Skip(1)) builder.ThenInclude(link);
            }
            builder.Select(fragment.Select.ToArray());
            foreach (var (field, value) in fragment.Filters)
                builder.Where(field, value ?? throw new StitchingException($"Concept '{concept.Name}' fragment '{fragment.Id}' has a null filter '{field}'."));
            builder.Take(fragment.Take);
            paths.Add(fragment.Id, path);
        }
        return builder.Build();
    }

    private static void CheckEnd(List<string> errors, Dictionary<string, WorkflowDomainMetadata> domains,
        string link, string domain, string entity, string field)
    {
        if (!domains.TryGetValue(domain, out var d)) { errors.Add($"Link '{link}' names unregistered domain '{domain}'."); return; }
        var e = d.Entities.FirstOrDefault(x => string.Equals(x.Name, entity, StringComparison.Ordinal));
        if (e is null) { errors.Add($"Link '{link}' names unknown entity '{domain}.{entity}'."); return; }
        if (!e.Fields.Contains(field, StringComparer.Ordinal) && !e.InternalFields.Contains(field, StringComparer.Ordinal))
            errors.Add($"Link '{link}' names unknown field '{domain}.{entity}.{field}'.");
    }
}
