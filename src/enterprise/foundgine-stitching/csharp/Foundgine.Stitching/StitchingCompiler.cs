namespace Foundgine.Stitching;

/// <summary>
/// Validates a collected declaration and freezes it. The structural rules are the ones the orchestration's loader
/// (ComposedVocabulary) enforces on the contract; checking them here means a bad declaration fails when the model is
/// built, before any JSON exists. Rules that need a domain's published vocabulary (does the field exist, is the filter
/// value in the field's value domain) stay with that loader.
/// </summary>
internal static class StitchingCompiler
{
    private sealed record CompiledLink(StitchedLink Link, EntityDefinition From, EntityDefinition To);

    private sealed record CompiledFragment(StitchedFragment Fragment, EntityDefinition Entity);

    public static StitchingModel Compile(StitchingContext context)
    {
        var problems = new List<string>();

        if (context.Domains.Count == 0) problems.Add("The composition registers no domain.");
        var queues = new HashSet<string>(StringComparer.Ordinal);
        foreach (var domain in context.Domains)
        {
            if (!IsDomainName(domain.Name))
                problems.Add($"domain {domain.Name}: the name must be lower-case letters, digits and '-', starting with a letter, at most 32 characters");
            if (!queues.Add(domain.TaskQueue))
                problems.Add($"domain {domain.Name}: task queue '{domain.TaskQueue}' is registered twice");
            var names = new HashSet<string>(StringComparer.Ordinal);
            foreach (var entity in domain.Entities)
                if (!names.Add(entity.EntityName))
                    problems.Add($"domain {domain.Name}: entity '{entity.EntityName}' is declared twice");
        }

        var links = new Dictionary<string, CompiledLink?>(StringComparer.Ordinal);
        foreach (var definition in context.Links)
        {
            if (links.ContainsKey(definition.Name))
            {
                problems.Add($"link {definition.Name}: declared twice");
                continue;
            }

            links[definition.Name] = CompileLink(context, definition, problems);
        }

        var concepts = new List<StitchedConcept>();
        var conceptNames = new HashSet<string>(StringComparer.Ordinal);
        foreach (var definition in context.Concepts)
        {
            if (!conceptNames.Add(definition.Name)) problems.Add($"concept {definition.Name}: declared twice");
            var concept = CompileConcept(context, definition, links, problems);
            if (concept is not null) concepts.Add(concept);
        }

        if (problems.Count > 0)
            throw new InvalidOperationException(
                "Invalid stitching configuration:" + string.Concat(problems.Select(p => "\n - " + p)));

        return new StitchingModel(
            context.Note,
            context.Domains.Select(d => new StitchedDomain(d.Name, d.TaskQueue, d.Vocabulary)).ToArray(),
            links.Values.Select(l => l!.Link).ToArray(),
            concepts.ToArray());
    }

    private static CompiledLink? CompileLink(StitchingContext context, LinkDefinition d, List<string> problems)
    {
        var what = $"link {d.Name}";
        var ok = true;
        if (!context.Entities.TryGetValue(d.SourceModel, out var source))
        {
            problems.Add($"{what}: {d.SourceModel.Name} is not declared by any domain");
            ok = false;
        }

        if (!context.Entities.TryGetValue(d.TargetModel, out var target))
        {
            problems.Add($"{what}: {d.TargetModel.Name} is not declared by any domain");
            ok = false;
        }

        if (d.SourceEntity is null || d.TargetEntity is null)
        {
            problems.Add($"{what}: Using<,>() is missing");
            ok = false;
        }
        else if (d.SourceEntity != d.SourceModel || d.TargetEntity != d.TargetModel)
        {
            problems.Add($"{what}: Using<,>() must name the same contract types as HasRelationship<,>() (a contract type is its own storage type)");
            ok = false;
        }

        if (d.ForeignKey is not { } foreignKey)
        {
            problems.Add($"{what}: HasForeignKey(...) or HasForeignKeyOnSource(...) is missing");
            ok = false;
        }
        else if (d.References is not { } references)
        {
            problems.Add($"{what}: References(...) is missing");
            ok = false;
        }
        else if (Unwrap(foreignKey.Type) != Unwrap(references.Type))
        {
            problems.Add($"{what}: foreign key {foreignKey.Name} ({foreignKey.Type.Name}) and key {references.Name} ({references.Type.Name}) have different types");
            ok = false;
        }

        if (!ok || source is null || target is null) return null;

        // From is always a field of the source, to a field of the target; which of the two is the foreign key depends on its side.
        var fromField = d.ForeignKeyOnTarget ? d.References!.Value.Name : d.ForeignKey!.Value.Name;
        var toField = d.ForeignKeyOnTarget ? d.ForeignKey!.Value.Name : d.References!.Value.Name;
        return new CompiledLink(
            new StitchedLink(d.Name,
                new FieldReference(source.Domain, source.EntityName, fromField),
                new FieldReference(target.Domain, target.EntityName, toField)),
            source, target);
    }

    private static StitchedConcept? CompileConcept(
        StitchingContext context, ConceptDefinition d, Dictionary<string, CompiledLink?> links, List<string> problems)
    {
        var name = $"concept {d.Name}";
        var before = problems.Count;

        EntityDefinition? subject = null;
        if (d.SubjectType is null || d.SubjectField is null) problems.Add($"{name}: needs a subject");
        else if (!context.Entities.TryGetValue(d.SubjectType, out subject))
            problems.Add($"{name}: subject {d.SubjectType.Name} is not declared by any domain");

        var anchors = new List<StitchedAnchor>();
        if (d.Anchors.Count == 0) problems.Add($"{name}: needs at least one anchor");
        foreach (var anchor in d.Anchors)
        {
            if (!context.Entities.TryGetValue(anchor.Entity, out var entity))
                problems.Add($"{name}: anchor {anchor.Entity.Name} is not declared by any domain");
            else anchors.Add(new StitchedAnchor(entity.Domain, entity.EntityName, anchor.OrFields.ToArray()));
        }

        if (d.Fragments.Count is 0 or > StitchingLimits.MaxFragments)
            problems.Add($"{name}: needs 1 to {StitchingLimits.MaxFragments} fragments");

        var seen = new Dictionary<string, CompiledFragment>(StringComparer.Ordinal);
        var fragments = new List<StitchedFragment>();
        foreach (var f in d.Fragments)
        {
            var what = $"{name} fragment {f.Id}";
            foreach (var mismatch in f.Mismatches) problems.Add($"{name} {mismatch}");
            if (seen.ContainsKey(f.Id))
            {
                problems.Add($"{what}: duplicate id");
                continue;
            }

            if (f.EntityType is null || f.Select.Count == 0)
            {
                problems.Add($"{what}: reads no field");
                continue;
            }

            if (!context.Entities.TryGetValue(f.EntityType, out var entity))
            {
                problems.Add($"{what}: {f.EntityType.Name} is not declared by any domain");
                continue;
            }

            foreach (var after in f.After)
                if (!seen.ContainsKey(after)) problems.Add($"{what}: after '{after}' must precede it");

            var filters = new HashSet<string>(StringComparer.Ordinal);
            foreach (var (field, _) in f.Filters)
                if (!filters.Add(field)) problems.Add($"{what}: filters {field} twice");

            if (f.Link is not null) CheckLink(f, entity, seen, links, what, problems);

            // The first fragment is the subject lookup; every other one is reached through a declared link.
            if (seen.Count == 0)
            {
                if (f.Link is not null || (subject is not null && !ReferenceEquals(entity, subject)))
                    problems.Add($"{what}: the first fragment must read the concept subject");
            }
            else if (f.Link is null) problems.Add($"{what}: needs a link");

            var fragment = new StitchedFragment(f.Id, entity.Domain, entity.EntityName, f.Select.ToArray(), f.After.ToArray(),
                f.Link, f.Bind, f.Filters.ToArray(), f.Take);
            seen[f.Id] = new CompiledFragment(fragment, entity);
            fragments.Add(fragment);
        }

        if (problems.Count > before || subject is null) return null;
        return new StitchedConcept(d.Name, d.Note,
            new StitchedSubject(new FieldReference(subject.Domain, subject.EntityName, d.SubjectField!), d.SelectedBy),
            anchors.ToArray(), fragments.ToArray());
    }

    private static void CheckLink(
        FragmentDefinition f, EntityDefinition entity, Dictionary<string, CompiledFragment> seen,
        Dictionary<string, CompiledLink?> links, string what, List<string> problems)
    {
        if (!links.TryGetValue(f.Link!, out var compiled))
        {
            problems.Add($"{what}: unknown link {f.Link}");
            return;
        }

        if (compiled is null) return; // the link itself is already reported

        if (!ReferenceEquals(compiled.To, entity))
            problems.Add($"{what}: link {f.Link} does not end at this entity");
        if (f.After.Count == 0)
        {
            problems.Add($"{what}: a linked fragment needs a parent in 'after'");
            return;
        }

        if (f.Bind is null) problems.Add($"{what}: bind must be single, first or map");
        if (!seen.TryGetValue(f.After[0], out var parent)) return; // reported as an ordering problem

        if (!ReferenceEquals(compiled.From, parent.Entity))
            problems.Add($"{what}: link {f.Link} does not start at parent {parent.Fragment.Id}");
        else if (!parent.Fragment.Select.Contains(compiled.Link.From.Field))
            problems.Add($"{what}: parent {parent.Fragment.Id} does not select {compiled.Link.From.Field}");
        if (f.Bind == FragmentBind.Map && parent.Fragment.Take > StitchingLimits.MaxListValues)
            problems.Add($"{what}: parent {parent.Fragment.Id} may return {parent.Fragment.Take} rows but a list filter holds at most {StitchingLimits.MaxListValues}");
    }

    private static Type Unwrap(Type type) => Nullable.GetUnderlyingType(type) ?? type;

    private static bool IsDomainName(string name)
    {
        if (name.Length is 0 or > 32 || name[0] is < 'a' or > 'z') return false;
        foreach (var c in name)
            if (c is not ((>= 'a' and <= 'z') or (>= '0' and <= '9') or '-')) return false;
        return true;
    }
}
