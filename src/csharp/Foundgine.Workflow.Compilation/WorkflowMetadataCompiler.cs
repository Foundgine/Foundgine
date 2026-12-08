using Foundgine.Core.Semantic.Configuration;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Authorization;
using WfCardinality = Foundgine.Workflow.Cardinality;

namespace Foundgine.Workflow.Compilation;

/// <summary>
/// Who owns which models, when one configuration spans several domains. A <c>HasRelationship</c> whose two ends have
/// different owners becomes a remote link; nobody declares "remote".
/// </summary>
public sealed class DomainTopology
{
    internal sealed record Entry(string Name, string TaskQueue, string TenantField, Type[] Models);

    internal List<Entry> Entries { get; } = [];

    public DomainTopology Domain(string name, string taskQueue, string tenantField, params Type[] models)
    {
        Entries.Add(new Entry(name, taskQueue, tenantField, models));
        return this;
    }
}

public sealed record CompiledWorkflowMetadata(IReadOnlyList<WorkflowDomainMetadata> Domains, IReadOnlyList<WorkflowLink> Links);

/// <summary>
/// Compiles the one fluent <see cref="FoundgineModel"/> (and its authorization) into the metadata a workflow plans with.
/// Nothing is declared twice: entities, keys and relationships come from <c>model.Build()</c>; what is readable, which
/// fields and which relationships come from the described <c>role</c>, the identity the workflow's activities run as;
/// claim scopes come from the model's declared <c>ClaimScope</c>s, recorded so the owning domain can require them.
/// </summary>
public static class WorkflowMetadataCompiler
{
    /// <summary>One domain owning every entity of the model.</summary>
    public static WorkflowDomainMetadata CompileDomain(FoundgineModel model, string domain, string taskQueue, string tenantField, string role) =>
        Compile(model, role, [new(domain, taskQueue, tenantField, null)]).Domains[0];

    /// <summary>Several domains over one configuration; links between entities of different owners come back in <c>Links</c>.</summary>
    public static CompiledWorkflowMetadata Compile(FoundgineModel model, DomainTopology topology, string role)
    {
        ArgumentNullException.ThrowIfNull(topology);
        var registry = model.Build();
        var owners = topology.Entries.Select(e => new Owner(e.Name, e.TaskQueue, e.TenantField, EntityNames(registry, e))).ToArray();
        return Compile(model, role, owners);
    }

    private sealed record Owner(string Name, string TaskQueue, string TenantField, HashSet<string>? Entities);

    private static HashSet<string> EntityNames(MetadataRegistry registry, DomainTopology.Entry entry)
    {
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var type in entry.Models)
        {
            var meta = registry.Models.FirstOrDefault(m => string.Equals(m.Name, type.Name, StringComparison.Ordinal))
                       ?? throw new StitchingException($"Domain '{entry.Name}': '{type.Name}' is not a model of this configuration.");
            var entity = registry.Entities.FirstOrDefault(e => meta.Entity is { } id && e.EntityId == id)
                         ?? throw new StitchingException($"Domain '{entry.Name}': model '{type.Name}' maps to no entity.");
            names.Add(entity.Name);
        }
        return names;
    }

    private static CompiledWorkflowMetadata Compile(FoundgineModel model, string role, Owner[] owners)
    {
        var registry = model.Build();
        var authorization = model.BuildAuthorization();
        var permissions = authorization.DescribeRole(role);
        var scopes = authorization.Scopes.ToLookup(s => s.Entity, StringComparer.Ordinal);
        var byId = registry.Entities.ToDictionary(e => e.EntityId);

        // entity name -> owning domain; a single owner without a list owns everything.
        var ownerOf = new Dictionary<string, string>(StringComparer.Ordinal);
        var errors = new List<string>();
        foreach (var entity in registry.Entities)
        {
            var matching = owners.Where(o => o.Entities is null || o.Entities.Contains(entity.Name)).ToArray();
            if (matching.Length == 0) errors.Add($"Entity '{entity.Name}' belongs to no domain.");
            else if (matching.Length > 1) errors.Add($"Entity '{entity.Name}' belongs to more than one domain.");
            else ownerOf[entity.Name] = matching[0].Name;
        }
        if (errors.Count > 0)
            throw new StitchingException("The domain topology is invalid:\n" + string.Join("\n", errors.Select(e => " - " + e)));

        var perDomain = owners.ToDictionary(o => o.Name, _ => new List<WorkflowEntity>(), StringComparer.Ordinal);
        var links = new List<WorkflowLink>();

        foreach (var e in registry.Entities.OrderBy(e => e.Name, StringComparer.Ordinal))
        {
            var domain = ownerOf[e.Name];
            var grant = permissions.Find(e.Name);
            var readable = grant is { CanRead: true };

            var names = e.EffectiveFields.Select(f => f.Name).Order(StringComparer.Ordinal).ToArray();
            var fields = readable ? names.Where(n => grant!.CanReadField(n)).ToArray() : [];
            var internalFields = readable ? names.Where(n => !grant!.CanReadField(n)).ToArray() : [];
            var key = (e.PrimaryKey is { } pk ? FieldOf(e, pk) : null) ?? "Id";
            var aliases = (e.Aliases ?? []).Select(a => new WorkflowAlias(a.Name, a.Weight ?? 0))
                .OrderBy(a => a.Alias, StringComparer.Ordinal).ToArray();

            var relationships = new List<WorkflowRelationship>();
            if (readable)
            {
                foreach (var r in registry.Relationships.Where(r => r.Source == e.EntityId).OrderBy(r => r.Name, StringComparer.Ordinal))
                {
                    // A relationship the role may not traverse, or whose target it may not read, does not exist for the workflow.
                    if (!grant!.CanReadRelationship(r.Name)) continue;
                    if (!byId.TryGetValue(r.Target, out var target)) continue;
                    if (permissions.Find(target.Name) is not { CanRead: true }) continue;
                    var from = FieldOf(e, r.SourceKey);
                    var to = FieldOf(target, r.TargetKey);
                    if (from is null || to is null) continue;
                    var cardinality = r.IsCollection ? WfCardinality.Many : WfCardinality.One;
                    if (string.Equals(ownerOf[target.Name], domain, StringComparison.Ordinal))
                        relationships.Add(new WorkflowRelationship(r.Name, target.Name, from, to, cardinality));
                    else
                        links.Add(new WorkflowLink(r.Name, domain, e.Name, from, ownerOf[target.Name], target.Name, to, cardinality));
                }
            }

            var entityScopes = readable
                ? scopes[e.Name].Select(s => new WorkflowScope(s.ClaimName, s.Member)).ToArray()
                : [];
            perDomain[domain].Add(new WorkflowEntity(e.Name, readable, key, fields, internalFields, aliases, relationships, entityScopes,
                grant?.NestedOnly ?? false));
        }

        var domains = owners.Select(o => new WorkflowDomainMetadata(o.Name, o.TaskQueue, o.TenantField, perDomain[o.Name])).ToArray();
        return new CompiledWorkflowMetadata(domains, links.OrderBy(l => l.FromDomain, StringComparer.Ordinal)
            .ThenBy(l => l.FromEntity, StringComparer.Ordinal).ThenBy(l => l.Name, StringComparer.Ordinal).ToArray());
    }

    private static string? FieldOf(EntityMetadata entity, ColumnReference column) =>
        entity.EffectiveFields.FirstOrDefault(f => f.Column == column)?.Name;
}
