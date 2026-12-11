using System.Security.Cryptography;
using System.Text;
using Foundgine.Workflow;

namespace Foundgine.Federation;

public sealed record FederationAlias(string Value, double Weight);
public sealed record FederationProperty(string Name, string Type);
public sealed record FederationRelationship(string Name, string Target, string Cardinality, string SourceProperty, string TargetProperty);

public sealed record FederationModel(string Name, string Version, string? Description, IReadOnlyList<FederationAlias> Aliases,
    IReadOnlyList<FederationProperty> Properties, IReadOnlyList<FederationRelationship> Relationships)
{
    public FederationProperty? Property(string name) => Properties.FirstOrDefault(p => p.Name == name);
    public FederationRelationship? Relationship(string name) => Relationships.FirstOrDefault(r => r.Name == name);
}

public sealed record FederationPredicate(string Property, string Op, string? Value, IReadOnlyList<string> Values);
public sealed record FederationMeasure(string Name, string Kind, string? Property);

public sealed record FederationCapability(string Name, string Version, string Kind, string Model, string? Description,
    IReadOnlyList<FederationAlias> Aliases, IReadOnlyList<string> IntentExamples, IReadOnlyList<string> RequiredClaims,
    IReadOnlyList<FederationPredicate> Where, string Identity, IReadOnlyList<FederationMeasure> Measures);

public sealed record FederationDomain(string Name, string? Namespace, string Version, string? Description, string Host,
    string Endpoint, string Fingerprint, IReadOnlyList<FederationModel> Models, IReadOnlyList<FederationCapability> Capabilities,
    IReadOnlyDictionary<string, IReadOnlyList<IReadOnlyDictionary<string, string?>>> Data)
{
    public FederationModel? Model(string name) => Models.FirstOrDefault(m => m.Name == name);
    public FederationCapability? Capability(string name) => Capabilities.FirstOrDefault(c => c.Name == name);
}

public sealed record FederationAnchor(string Domain, string Model, string Property);

public sealed record FederationIdentity(string Name, string Canonical, string Owner, IReadOnlyList<FederationAnchor> Anchors)
{
    public FederationAnchor? Anchor(string domain) => Anchors.FirstOrDefault(a => a.Domain == domain);
}

public sealed record FederationContractRelationship(string Name, string Identity, string TargetDomain, string TargetModel, string Cardinality);

public sealed record FederationContract(IReadOnlyList<FederationIdentity> Identities, IReadOnlyList<FederationContractRelationship> Relationships)
{
    public FederationIdentity? Identity(string name) => Identities.FirstOrDefault(i => i.Name == name);
}

public sealed record FederationCaller(string Name, string Token, IReadOnlyList<string> Claims);
public sealed record FederationOutputField(string Name, string From);

public sealed record FederationWorkflow(string Name, string Version, string IntentName, string SubjectIdentity, string SubjectDomain,
    string SubjectCapability, IReadOnlyList<string> Domains, string Combine, int MaxSteps, string OutputEntity,
    IReadOnlyList<FederationOutputField> Fields);

public sealed record FederationDefinition(string Root, string Name, string Version, IReadOnlyList<FederationDomain> Domains,
    FederationContract Contract, IReadOnlyList<FederationCaller> Callers, IReadOnlyList<FederationWorkflow> Workflows)
{
    public FederationDomain? Domain(string name) => Domains.FirstOrDefault(d => d.Name == name);
    public FederationCaller? CallerByName(string name) => Callers.FirstOrDefault(c => c.Name == name);
    /// <summary>Compares every configured token in constant time per comparison, so a mismatch position does not leak.</summary>
    public FederationCaller? CallerByToken(string token)
    {
        var given = System.Text.Encoding.UTF8.GetBytes(token);
        FederationCaller? found = null;
        foreach (var c in Callers)
            if (System.Security.Cryptography.CryptographicOperations.FixedTimeEquals(System.Text.Encoding.UTF8.GetBytes(c.Token), given) && found is null) found = c;
        return found;
    }
    public FederationWorkflow? Workflow(string name) => Workflows.FirstOrDefault(w => w.Name == name);
}

/// <summary>Loads and validates the whole federation. Mirrors the Java <c>Definitions</c> class.</summary>
public static class FederationDefinitions
{
    public static FederationDefinition Load(string definitionsRoot)
    {
        var root = Path.GetFullPath(definitionsRoot);
        var enterprise = Map(Read(Path.Combine(root, "integration", "enterprise.yaml")), "enterprise.yaml");
        if (Str(enterprise, "schemaVersion") != "1") throw Invalid("enterprise.yaml: schemaVersion must be 1");
        var fed = Map(enterprise.GetValueOrDefault("federation"), "federation");
        var domains = new List<FederationDomain>();
        foreach (var reference in Maps(enterprise.GetValueOrDefault("domains"), "domains"))
        {
            var dir = Path.GetFullPath(Path.Combine(root, Req(reference, "path")));
            if (!dir.StartsWith(root + Path.DirectorySeparatorChar, StringComparison.Ordinal)) throw Invalid("domain path escapes the definitions root");
            domains.Add(LoadDomain(dir, Req(reference, "name"), Req(reference, "host"), Req(reference, "endpoint")));
        }
        var contract = LoadContract(Map(Read(Path.Combine(root, Req(enterprise, "contract"))), "contract"));
        var callers = Maps(Map(Read(Path.Combine(root, Req(enterprise, "callers"))), "callers").GetValueOrDefault("callers"), "callers")
            .Select(c => new FederationCaller(Req(c, "name"), Req(c, "token"), Strings(c.GetValueOrDefault("claims")))).ToArray();
        var workflows = Strings(enterprise.GetValueOrDefault("workflows")).Select(w => LoadWorkflow(Map(Read(Path.Combine(root, w)), w))).ToArray();
        var platformErrors = PlatformRules.Check(root, enterprise, Maps(enterprise.GetValueOrDefault("domains"), "domains"));
        platformErrors.AddRange(CaptureRules.Check(root, enterprise));
        if (platformErrors.Count > 0) throw Invalid("platform rules failed:\n" + string.Join("\n", platformErrors));
        var federation = new FederationDefinition(root, Req(fed, "name"), Req(fed, "version"), domains, contract, callers, workflows);
        Validate(federation);
        return federation;
    }

    private static FederationDomain LoadDomain(string dir, string expectedName, string host, string endpoint)
    {
        var domainText = Text(Path.Combine(dir, "domain.yaml"));
        var modelText = Text(Path.Combine(dir, "model.yaml"));
        var doc = Map(Yaml.Parse(domainText), "domain.yaml");
        var header = Map(doc.GetValueOrDefault("domain"), "domain");
        var name = Req(header, "name");
        if (name != expectedName) throw Invalid($"domain '{name}' is registered as '{expectedName}'");
        var models = new List<FederationModel>();
        foreach (var m in Maps(Map(Yaml.Parse(modelText), "model.yaml").GetValueOrDefault("models"), "models"))
        {
            var semantic = m.GetValueOrDefault("semantic") is null ? new Dictionary<string, object?>() : Map(m["semantic"], "semantic");
            var props = Maps(m.GetValueOrDefault("properties"), "properties").Select(p => new FederationProperty(Req(p, "name"), Req(p, "type"))).ToArray();
            var rels = Maps(semantic.GetValueOrDefault("relationships"), "relationships").Select(r => new FederationRelationship(
                Req(r, "name"), Req(r, "target"), Req(r, "cardinality"), Req(r, "sourceProperty"), Req(r, "targetProperty"))).ToArray();
            models.Add(new FederationModel(Req(m, "name"), Req(m, "version"), Str(m, "description"), Aliases(semantic.GetValueOrDefault("aliases")), props, rels));
        }
        var caps = new List<FederationCapability>();
        foreach (var c in Maps(doc.GetValueOrDefault("capabilities"), "capabilities"))
        {
            var where = Maps(c.GetValueOrDefault("where"), "where").Select(p => new FederationPredicate(Req(p, "property"), Req(p, "op"),
                Str(p, "value"), Strings(p.GetValueOrDefault("values")))).ToArray();
            var measures = new List<FederationMeasure>();
            foreach (var m in Maps(c.GetValueOrDefault("measures"), "measures"))
            {
                var kind = m.ContainsKey("value") ? "value" : m.ContainsKey("sum") ? "sum" : m.ContainsKey("count") ? "count"
                    : m.ContainsKey("collect") ? "collect" : throw Invalid($"measure '{Str(m, "name")}' needs value, sum, count or collect");
                measures.Add(new FederationMeasure(Req(m, "name"), kind, kind == "count" ? null : Req(m, kind)));
            }
            caps.Add(new FederationCapability(Req(c, "name"), Req(c, "version"), Req(c, "kind"), Req(c, "model"), Str(c, "description"),
                Aliases(c.GetValueOrDefault("aliases")), Strings(c.GetValueOrDefault("intentExamples")), Strings(c.GetValueOrDefault("requiredClaims")),
                where, Req(c, "identity"), measures));
        }
        var data = new Dictionary<string, IReadOnlyList<IReadOnlyDictionary<string, string?>>>(StringComparer.Ordinal);
        var dataPath = Path.Combine(dir, "data.yaml");
        if (File.Exists(dataPath))
            foreach (var (model, rows) in Map(Map(Read(dataPath), "data.yaml").GetValueOrDefault("data"), "data"))
                data[model] = Maps(rows, "data rows").Select(r => (IReadOnlyDictionary<string, string?>)r.ToDictionary(
                    x => x.Key, x => x.Value?.ToString(), StringComparer.Ordinal)).ToArray();
        return new FederationDomain(name, Str(header, "namespace"), Req(header, "version"), Str(header, "description"), host, endpoint,
            Fingerprint(domainText, modelText), models, caps, data);
    }

    private static FederationContract LoadContract(Dictionary<string, object?> doc)
    {
        var ids = Maps(doc.GetValueOrDefault("identities"), "identities").Select(i => new FederationIdentity(Req(i, "name"), Req(i, "canonical"),
            Req(i, "owner"), Maps(i.GetValueOrDefault("anchors"), "anchors").Select(a => new FederationAnchor(Req(a, "domain"), Req(a, "model"), Req(a, "property"))).ToArray())).ToArray();
        var rels = Maps(doc.GetValueOrDefault("relationships"), "relationships").Select(r =>
        {
            var target = Map(r.GetValueOrDefault("target"), "target");
            return new FederationContractRelationship(Req(r, "name"), Req(r, "identity"), Req(target, "domain"), Req(target, "model"), Req(r, "cardinality"));
        }).ToArray();
        return new FederationContract(ids, rels);
    }

    private static FederationWorkflow LoadWorkflow(Dictionary<string, object?> doc)
    {
        var intent = Map(doc.GetValueOrDefault("intent"), "intent");
        var subject = Map(doc.GetValueOrDefault("subject"), "subject");
        var execution = Map(doc.GetValueOrDefault("execution"), "execution");
        var output = Map(doc.GetValueOrDefault("output"), "output");
        if (Str(execution, "mode") != "derived") throw Invalid("workflow execution.mode must be 'derived'");
        if (Str(execution, "combine") != "intersect") throw Invalid("workflow execution.combine must be 'intersect'");
        var fields = Maps(output.GetValueOrDefault("fields"), "fields").Select(f => new FederationOutputField(Req(f, "name"), Req(f, "from"))).ToArray();
        return new FederationWorkflow(Req(doc, "name"), Req(doc, "version"), Req(intent, "name"), Req(subject, "identity"), Req(subject, "domain"),
            Req(subject, "capability"), Strings(doc.GetValueOrDefault("domains")), Str(execution, "combine")!,
            int.Parse(Req(execution, "maxSteps"), System.Globalization.CultureInfo.InvariantCulture), Req(output, "entity"), fields);
    }

    private static readonly HashSet<string> Ops = ["eq", "ne", "in", "before", "after"];

    /// <summary>Whole-integration validation: every reference resolves and every capability lands on a declared identity anchor.</summary>
    private static void Validate(FederationDefinition f)
    {
        var names = new HashSet<string>(StringComparer.Ordinal);
        foreach (var d in f.Domains)
        {
            if (!names.Add(d.Name)) throw Invalid($"duplicate domain '{d.Name}'");
            var capNames = new HashSet<string>(StringComparer.Ordinal);
            foreach (var c in d.Capabilities)
            {
                var where = d.Name + "." + c.Name;
                if (!capNames.Add(c.Name)) throw Invalid("duplicate capability " + where);
                if (c.Kind is not ("entity" or "filter")) throw Invalid(where + ": kind must be entity or filter");
                var model = d.Model(c.Model) ?? throw Invalid(where + ": unknown model " + c.Model);
                foreach (var p in c.Where)
                {
                    if (model.Property(p.Property) is null) throw Invalid(where + ": unknown property " + p.Property);
                    if (!Ops.Contains(p.Op)) throw Invalid(where + ": unsupported op " + p.Op);
                    if (p.Op == "in" ? p.Values.Count == 0 : p.Value is null) throw Invalid(where + ": predicate needs a value");
                }
                var measureNames = new HashSet<string>(StringComparer.Ordinal);
                foreach (var m in c.Measures)
                {
                    if (!measureNames.Add(m.Name)) throw Invalid(where + ": duplicate measure " + m.Name);
                    if (m.Property is not null && model.Property(m.Property) is null) throw Invalid(where + ": unknown property " + m.Property);
                }
                if (c.Kind == "filter" && c.Aliases.Count == 0) throw Invalid(where + ": filter capabilities need aliases");
                ResolveIdentityTarget(d, model, c.Identity, where);
            }
            foreach (var m in d.Models)
            foreach (var r in m.Relationships)
            {
                var target = d.Model(r.Target);
                if (target is null || m.Property(r.SourceProperty) is null || target.Property(r.TargetProperty) is null)
                    throw Invalid($"{d.Name}.{m.Name}.{r.Name}: relationship does not resolve");
            }
        }
        foreach (var i in f.Contract.Identities)
        {
            if (f.Domain(i.Owner) is null) throw Invalid($"identity {i.Name}: unknown owner {i.Owner}");
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (var a in i.Anchors)
            {
                if (f.Domain(a.Domain)?.Model(a.Model)?.Property(a.Property) is null)
                    throw Invalid($"identity {i.Name}: anchor {a.Domain}.{a.Model}.{a.Property} does not resolve");
                if (!seen.Add(a.Domain)) throw Invalid($"identity {i.Name}: one anchor per domain");
            }
        }
        foreach (var r in f.Contract.Relationships)
            if (f.Contract.Identity(r.Identity) is null || f.Domain(r.TargetDomain)?.Model(r.TargetModel) is null)
                throw Invalid($"contract relationship {r.Name} does not resolve");
        var tokens = new HashSet<string>(StringComparer.Ordinal);
        foreach (var c in f.Callers) if (!tokens.Add(c.Token)) throw Invalid("duplicate caller token");
        foreach (var w in f.Workflows)
        {
            var identity = f.Contract.Identity(w.SubjectIdentity) ?? throw Invalid($"{w.Name}: unknown subject identity {w.SubjectIdentity}");
            foreach (var dn in w.Domains)
            {
                var d = f.Domain(dn) ?? throw Invalid($"{w.Name}: unknown domain {dn}");
                var anchor = identity.Anchor(dn) ?? throw Invalid($"{w.Name}: domain {dn} has no anchor for {identity.Name}");
                foreach (var c in d.Capabilities)
                {
                    var target = ResolveIdentityTarget(d, d.Model(c.Model)!, c.Identity, dn + "." + c.Name);
                    if (target != anchor.Model + "." + anchor.Property)
                        throw Invalid($"{dn}.{c.Name}: identity resolves to {target}, not the {identity.Name} anchor");
                }
            }
            var subject = f.Domain(w.SubjectDomain)?.Capability(w.SubjectCapability);
            if (subject is null || subject.Kind != "entity") throw Invalid($"{w.Name}: subject capability must be an entity capability");
            if (w.SubjectDomain != identity.Owner) throw Invalid($"{w.Name}: subject domain must own the identity");
            var outputs = new HashSet<string>(StringComparer.Ordinal);
            foreach (var o in w.Fields)
            {
                if (!outputs.Add(o.Name)) throw Invalid($"{w.Name}: duplicate output field {o.Name}");
                if (o.From == "identity") continue;
                var parts = o.From.Split('.');
                var c = parts.Length == 3 ? f.Domain(parts[0])?.Capability(parts[1]) : null;
                if (c is null || !w.Domains.Contains(parts[0]) || c.Measures.All(m => m.Name != parts[2]))
                    throw Invalid($"{w.Name}: output {o.Name} source {o.From} does not resolve");
            }
            if (w.MaxSteps is < 2 or > 32) throw Invalid($"{w.Name}: maxSteps must be in [2,32]");
        }
    }

    internal static string ResolveIdentityTarget(FederationDomain d, FederationModel model, string path, string where)
    {
        var parts = path.Split('.');
        if (parts.Length == 1 && model.Property(parts[0]) is not null) return model.Name + "." + parts[0];
        if (parts.Length == 2)
        {
            var rel = model.Relationship(parts[0]);
            var target = rel is null ? null : d.Model(rel.Target);
            if (rel is not null && target is not null && rel.Cardinality == "one" && target.Property(parts[1]) is not null)
                return target.Name + "." + parts[1];
        }
        throw Invalid($"{where}: identity path '{path}' does not resolve");
    }

    /// <summary>Grounding view of one domain, in the shared intent-domain-metadata contract. Text is normalized.</summary>
    public static IntentDomainMetadata Metadata(FederationDomain d)
    {
        var models = d.Models.Select(m => new IntentModelMetadata(m.Name, m.Version, FederationLexicon.Normalize(m.Description), Alias(m.Aliases),
            m.Properties.Select(p => new IntentFieldMetadata(p.Name, p.Type, true, [])).ToArray(),
            m.Relationships.Select(r => new IntentRelationshipMetadata(r.Name, r.Target, r.Cardinality, [])).ToArray(), ["memory"])).ToArray();
        var services = new List<IntentServiceMetadata>();
        var subworkflows = new List<IntentSubworkflowMetadata>();
        foreach (var c in d.Capabilities.Where(c => c.Kind == "filter"))
        {
            string[] caps = [d.Name + "." + c.Name];
            var model = d.Model(c.Model)!;
            services.Add(new IntentServiceMetadata(c.Name, c.Version, FederationLexicon.Normalize(c.Description), Alias(c.Aliases),
                c.IntentExamples.Select(FederationLexicon.Normalize).ToArray(), caps, null, null,
                new IntentServiceImplementation("workflow", c.Name + "Workflow"), c.RequiredClaims));
            subworkflows.Add(new IntentSubworkflowMetadata(c.Name + "Workflow", c.Version, "", [], [],
                [new IntentSubworkflowModelReference(d.Name, model.Name, model.Version, "read")], caps, [c.Name], c.RequiredClaims));
        }
        var doc = new IntentDomainMetadata(IntentDomainMetadataEndpoint.Schema, d.Name, d.Version, d.Fingerprint, models, [], services, [], subworkflows);
        doc.Validate();
        return doc;
    }

    private static IntentAlias[] Alias(IReadOnlyList<FederationAlias> aliases) =>
        aliases.Select(a => new IntentAlias(FederationLexicon.Normalize(a.Value), a.Weight, (int)Math.Round(a.Weight * 100, MidpointRounding.AwayFromZero))).ToArray();

    /// <summary>SHA-256 over the vocabulary and model files with LF line endings; data rows are provider state, not metadata.</summary>
    public static string Fingerprint(string domainYaml, string modelYaml) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(domainYaml.Replace("\r\n", "\n") + "\n---\n" + modelYaml.Replace("\r\n", "\n"))));

    // ---- typed accessors ----
    private static string Text(string path)
    {
        try { return File.ReadAllText(path, Encoding.UTF8); }
        catch (IOException e) { throw Invalid($"cannot read {path}: {e.Message}"); }
    }
    internal static object? Read(string path) => Yaml.Parse(Text(path));
    internal static Dictionary<string, object?> Map(object? o, string what) =>
        o as Dictionary<string, object?> ?? throw Invalid(what + " must be a mapping");
    internal static List<Dictionary<string, object?>> Maps(object? o, string what) =>
        o is null ? [] : o is List<object?> list ? list.Select(x => Map(x, what + " item")).ToList() : throw Invalid(what + " must be a sequence");
    internal static IReadOnlyList<string> Strings(object? o) =>
        o is null ? [] : o is List<object?> list ? list.Select(x => x as string ?? throw Invalid("expected a string")).ToArray()
            : throw Invalid("expected a sequence of strings");
    private static string? Str(Dictionary<string, object?> m, string key) => m.GetValueOrDefault(key) switch
    {
        null => null,
        string s => s,
        _ => throw Invalid($"'{key}' must be a scalar"),
    };
    internal static string Req(Dictionary<string, object?> m, string key)
    {
        var v = Str(m, key);
        return string.IsNullOrWhiteSpace(v) ? throw Invalid($"'{key}' is required") : v;
    }
    private static IReadOnlyList<FederationAlias> Aliases(object? o)
    {
        if (o is null) return [];
        if (o is not List<object?> list) throw Invalid("aliases must be a sequence");
        return list.Select(a =>
        {
            if (a is string s) return new FederationAlias(s, 1.0);
            var m = Map(a, "alias");
            var w = double.Parse(Req(m, "weight"), System.Globalization.CultureInfo.InvariantCulture);
            if (!(w >= 0 && w <= 1)) throw Invalid("alias weight must be in [0,1]");
            return new FederationAlias(Req(m, "value"), w);
        }).ToArray();
    }
    private static ArgumentException Invalid(string message) => new("Federation definition: " + message);
}
