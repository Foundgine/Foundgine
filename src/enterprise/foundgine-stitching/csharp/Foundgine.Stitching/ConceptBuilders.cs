using System.Linq.Expressions;

namespace Foundgine.Stitching;

/// <summary>A concept: a named question over several domains, answered by an ordered set of linked reads.</summary>
public sealed class FoundgineConceptBuilder
{
    private readonly ConceptDefinition _definition;

    internal FoundgineConceptBuilder(ConceptDefinition definition) => _definition = definition;

    public FoundgineConceptBuilder Note(string text)
    {
        _definition.Note = text ?? "";
        return this;
    }

    /// <summary>The field that names the subject, and the key it is looked up by (the entity key when omitted).</summary>
    public FoundgineConceptBuilder Subject<TModel>(
        Expression<Func<TModel, object?>> field, Expression<Func<TModel, object?>>? selectedBy = null)
    {
        _definition.SubjectType = typeof(TModel);
        _definition.SubjectField = ConfigurationExpression.Member(field).Name;
        _definition.SelectedBy = selectedBy is null ? null : ConfigurationExpression.Member(selectedBy).Name;
        return this;
    }

    /// <summary>A plan must read this entity, or (with fields) one of them, to answer the concept.</summary>
    public FoundgineConceptBuilder Anchor<TModel>(params Expression<Func<TModel, object?>>[] orFields)
    {
        ArgumentNullException.ThrowIfNull(orFields);
        _definition.Anchors.Add(new AnchorDefinition(typeof(TModel),
            orFields.Select(f => ConfigurationExpression.Member(f).Name).ToArray()));
        return this;
    }

    /// <summary>One read of the concept: which fields of which entity, after which fragment, through which link.</summary>
    public FoundgineConceptBuilder Fragment(string id, Action<FoundgineFragmentBuilder> configure)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(id);
        ArgumentNullException.ThrowIfNull(configure);
        var fragment = new FragmentDefinition(id.Trim());
        configure(new FoundgineFragmentBuilder(fragment));
        _definition.Fragments.Add(fragment);
        return this;
    }
}

public sealed class FoundgineFragmentBuilder
{
    private readonly FragmentDefinition _definition;

    internal FoundgineFragmentBuilder(FragmentDefinition definition) => _definition = definition;

    /// <summary>The fields this fragment selects; all of one entity.</summary>
    public FoundgineFragmentBuilder Reads<TModel>(params Expression<Func<TModel, object?>>[] fields)
    {
        ArgumentNullException.ThrowIfNull(fields);
        if (fields.Length == 0)
            throw new ArgumentException($"Fragment '{_definition.Id}' reads no field.", nameof(fields));
        Use(typeof(TModel));
        foreach (var field in fields) _definition.Select.Add(ConfigurationExpression.Member(field).Name);
        return this;
    }

    /// <summary>The fragments that must run first; the first one is the parent the link binds from.</summary>
    public FoundgineFragmentBuilder After(params string[] fragments)
    {
        ArgumentNullException.ThrowIfNull(fragments);
        _definition.After.AddRange(fragments);
        return this;
    }

    /// <summary>The link (a name given in <c>Connection</c>) this fragment is reached through.</summary>
    public FoundgineFragmentBuilder Link(string name)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        _definition.Link = name.Trim();
        return this;
    }

    public FoundgineFragmentBuilder Bind(FragmentBind how)
    {
        _definition.Bind = how;
        return this;
    }

    /// <summary>A literal filter: the field equals the value.</summary>
    public FoundgineFragmentBuilder Where<TModel>(Expression<Func<TModel, object?>> field, string value)
    {
        ArgumentNullException.ThrowIfNull(value);
        Use(typeof(TModel));
        _definition.Filters.Add(new(ConfigurationExpression.Member(field).Name, value));
        return this;
    }

    public FoundgineFragmentBuilder Take(int rows)
    {
        ArgumentOutOfRangeException.ThrowIfLessThan(rows, 1);
        _definition.Take = rows;
        return this;
    }

    private void Use(Type type)
    {
        if (_definition.EntityType is null) _definition.EntityType = type;
        else if (_definition.EntityType != type)
            _definition.Mismatches.Add(
                $"fragment {_definition.Id}: uses {type.Name} and {_definition.EntityType.Name}; one fragment reads one entity");
    }
}
