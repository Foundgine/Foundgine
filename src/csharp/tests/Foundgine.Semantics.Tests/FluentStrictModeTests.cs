using Foundgine.Core.Semantic.Configuration;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>
/// <c>model.Strict()</c>: the build rejects what lenient mode fills in silently (implicit model and persistence
/// configuration, a convention key, a model with no map, a persistence configuration nothing uses).
/// </summary>
public sealed class FluentStrictModeTests
{
    private sealed class Thing
    {
        public int Id { get; set; }
        public string Name { get; set; } = "";
    }

    private sealed class Other
    {
        public int Id { get; set; }
    }

    private sealed class Spare
    {
        public int Id { get; set; }
    }

    private sealed class Model(Action<FoundgineModelBuilder> configure) : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model) => configure(model);
    }

    private static void Explicit(FoundgineModelBuilder model)
    {
        model.Semantic<Thing>(s => s.ToEntity("Items"));
        model.Persistence<Thing>(p => p.ToTable("things").HasKey(x => x.Id));
        model.Configure(new FoundgineIdentityEntityMap<Thing>());
    }

    private static string Errors(Action<FoundgineModelBuilder> configure) =>
        Assert.Throws<InvalidOperationException>(() => new Model(configure).Build()).Message;

    [Fact]
    public void A_fully_explicit_model_builds_in_strict_mode()
    {
        var registry = new Model(m => { m.Strict(); Explicit(m); }).Build();

        Assert.Equal("Items", registry.Entities.Single().Name);
    }

    [Fact]
    public void Strict_does_not_depend_on_call_order()
    {
        var registry = new Model(m => { Explicit(m); m.Strict(); }).Build();

        Assert.Single(registry.Entities);
    }

    [Fact]
    public void Lenient_mode_is_unchanged()
    {
        var registry = new Model(m => m.Configure(new FoundgineIdentityEntityMap<Thing>())).Build();

        Assert.Equal("Thing", registry.Entities.Single().Name);
    }

    [Fact]
    public void An_entity_map_alone_is_rejected()
    {
        var message = Errors(m => { m.Strict(); m.Configure(new FoundgineIdentityEntityMap<Thing>()); });

        Assert.Contains("Strict: Thing is mapped but has no model configuration", message);
        Assert.Contains("Strict: Thing is mapped but has no persistence configuration", message);
    }

    [Fact]
    public void A_convention_key_is_rejected()
    {
        var message = Errors(m =>
        {
            m.Strict();
            m.Semantic<Thing>(s => s.ToEntity("Items"));
            m.Persistence<Thing>(p => p.ToTable("things"));
            m.Configure(new FoundgineIdentityEntityMap<Thing>());
        });

        Assert.Contains("Strict: Thing declares no key", message);
    }

    [Fact]
    public void A_model_with_no_map_is_rejected()
    {
        var message = Errors(m => { m.Strict(); Explicit(m); m.Semantic<Other>(s => s.ToEntity("Others")); });

        Assert.Contains("Strict: model Other has no entity map", message);
    }

    [Fact]
    public void An_unused_persistence_configuration_is_rejected()
    {
        var message = Errors(m => { m.Strict(); Explicit(m); m.Persistence<Spare>(p => p.ToTable("spares").HasKey(x => x.Id)); });

        Assert.Contains("Strict: persistence configuration for Spare is not used", message);
    }

    [Fact]
    public void Every_violation_is_reported_in_one_exception()
    {
        var message = Errors(m =>
        {
            m.Strict();
            Explicit(m);
            m.Semantic<Other>(s => s.ToEntity("Others"));
            m.Persistence<Spare>(p => p.ToTable("spares"));
        });

        Assert.Contains("model Other has no entity map", message);
        Assert.Contains("persistence configuration for Spare is not used", message);
    }
}
