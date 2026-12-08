namespace Foundgine.Stitching;

/// <summary>A reference to one field of one entity of one domain.</summary>
public sealed record FieldReference(string Domain, string Entity, string Field);

public sealed record StitchedDomain(string Name, string TaskQueue, string Vocabulary);

/// <summary>A link between two fields: the value of <see cref="From"/> in a parent row selects the rows whose <see cref="To"/> equals it.</summary>
public sealed record StitchedLink(string Name, FieldReference From, FieldReference To);

public sealed record StitchedAnchor(string Domain, string Entity, IReadOnlyList<string> OrFields);

public sealed record StitchedSubject(FieldReference Field, string? SelectedBy);

public sealed record StitchedFragment(
    string Id, string Domain, string Entity, IReadOnlyList<string> Select, IReadOnlyList<string> After, string? Link,
    FragmentBind? Bind, IReadOnlyList<KeyValuePair<string, string>> Filters, int Take);

public sealed record StitchedConcept(
    string Name, string Note, StitchedSubject Subject, IReadOnlyList<StitchedAnchor> Anchors,
    IReadOnlyList<StitchedFragment> Fragments);

/// <summary>
/// The compiled stitching configuration: plain immutable data, produced by <c>Build()</c>. <see cref="ToJson"/> is the
/// composition contract (<c>contracts/semantic/composition.v1.json</c>) the orchestration loads; the Java library emits the
/// same bytes for the same declaration.
/// </summary>
public sealed record StitchingModel(
    string Note, IReadOnlyList<StitchedDomain> Domains, IReadOnlyList<StitchedLink> Links, IReadOnlyList<StitchedConcept> Concepts)
{
    public const string Schema = "foundgine.semantic-composition.v1";

    /// <summary>The composition contract: UTF-8 text, LF line ends, two-space indent, keys in a fixed order.</summary>
    public string ToJson()
    {
        var root = new JsonObject
        {
            { "schema", Schema },
            { "note", Note },
            { "domains", Array(Domains, d => new JsonObject { { "name", d.Name }, { "taskQueue", d.TaskQueue }, { "vocabulary", d.Vocabulary } }) },
            { "links", Array(Links, l => new JsonObject { { "name", l.Name }, { "from", Field(l.From) }, { "to", Field(l.To) } }) },
            { "concepts", Array(Concepts, Concept) }
        };
        var text = new System.Text.StringBuilder();
        JsonText.Write(text, root, 0);
        return text.Append('\n').ToString();
    }

    private static JsonObject Field(FieldReference r) =>
        new() { { "domain", r.Domain }, { "entity", r.Entity }, { "field", r.Field } };

    private static JsonObject Concept(StitchedConcept c)
    {
        var subject = Field(c.Subject.Field);
        if (c.Subject.SelectedBy is not null) subject.Add("selectedBy", c.Subject.SelectedBy);
        return new JsonObject
        {
            { "name", c.Name },
            { "note", c.Note },
            { "subject", subject },
            { "anchors", Array(c.Anchors, a =>
                {
                    var o = new JsonObject { { "domain", a.Domain }, { "entity", a.Entity } };
                    if (a.OrFields.Count > 0) o.Add("orFields", Strings(a.OrFields));
                    return o;
                }) },
            { "fragments", Array(c.Fragments, Fragment) }
        };
    }

    private static JsonObject Fragment(StitchedFragment f)
    {
        var o = new JsonObject { { "id", f.Id }, { "domain", f.Domain }, { "entity", f.Entity }, { "select", Strings(f.Select) } };
        if (f.After.Count > 0) o.Add("after", Strings(f.After));
        if (f.Link is not null) o.Add("link", f.Link);
        if (f.Bind is { } bind) o.Add("bind", bind switch
        {
            FragmentBind.Single => "single",
            FragmentBind.First => "first",
            _ => "map"
        });
        if (f.Filters.Count > 0)
        {
            var filters = new JsonObject();
            foreach (var (field, value) in f.Filters) filters.Add(field, value);
            o.Add("filters", filters);
        }

        o.Add("take", f.Take);
        return o;
    }

    private static JsonArray Strings(IEnumerable<string> values)
    {
        var array = new JsonArray();
        foreach (var value in values) array.Add(value);
        return array;
    }

    private static JsonArray Array<T>(IEnumerable<T> items, Func<T, JsonObject> map)
    {
        var array = new JsonArray();
        foreach (var item in items) array.Add(map(item));
        return array;
    }
}
