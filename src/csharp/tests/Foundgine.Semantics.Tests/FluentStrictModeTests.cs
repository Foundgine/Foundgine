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

    // ---- optional rules ---------------------------------------------------------------

    private sealed class Item
    {
        public int Id { get; set; }
        public string Name { get; set; } = "";
        public string Note { get; set; } = "";
    }

    private sealed class ItemRow
    {
        public int Id { get; set; }
        public string Name { get; set; } = "";
        public string Legacy { get; set; } = "";
    }

    /// <summary>Maps Id and Name only; <c>Note</c> is left unmapped unless <paramref name="ignoreNote"/> is set.</summary>
    private sealed class ItemMap(bool ignoreNote) : FoundgineEntityMap<Item, ItemRow>
    {
        public override void Configure(FoundgineEntityMapBuilder<Item, ItemRow> map)
        {
            map.Property(x => x.Id).To(e => e.Id);
            map.Property(x => x.Name).To(e => e.Name);
            if (ignoreNote) map.Ignore(x => x.Note);
        }
    }

    private static void Items(FoundgineModelBuilder m, bool ignoreNote, Action<FoundginePersistenceBuilder<ItemRow>> persistence)
    {
        m.Semantic<Item>(s => s.ToEntity("Items"));
        m.Persistence<ItemRow>(persistence);
        m.Configure(new ItemMap(ignoreNote));
    }

    private static void Declared(FoundginePersistenceBuilder<ItemRow> p) =>
        p.ToTable("items").HasKey(x => x.Id).Property(x => x.Name);

    [Fact]
    public void Core_strict_alone_accepts_unmapped_members_and_implicit_columns()
    {
        var registry = new Model(m => { m.Strict(); Items(m, false, p => p.ToTable("items").HasKey(x => x.Id)); }).Build();

        Assert.Single(registry.Entities);
    }

    [Fact]
    public void An_unmapped_member_is_rejected_unless_ignored()
    {
        var message = Errors(m => { m.Strict(FoundgineStrictRules.UnmappedMembers); Items(m, false, Declared); });
        Assert.Contains("model member 'Note' is not mapped", message);

        var registry = new Model(m => { m.Strict(FoundgineStrictRules.UnmappedMembers); Items(m, true, Declared); }).Build();
        Assert.Single(registry.Entities);
    }

    [Fact]
    public void Convention_ignore_counts_as_an_explicit_ignore()
    {
        var registry = new Model(m =>
        {
            m.Strict(FoundgineStrictRules.UnmappedMembers);
            m.Semantic<Thing>(s => s.ToEntity("Items"));
            m.Persistence<Thing>(p => p.ToTable("things").HasKey(x => x.Id));
            m.Configure(new IgnoringIdentityMap());
        }).Build();

        Assert.Single(registry.Entities);
    }

    private sealed class IgnoringIdentityMap : FoundgineEntityMap<Thing, Thing>
    {
        public override void Configure(FoundgineEntityMapBuilder<Thing, Thing> map) => map.Convention(x => x.Name);
    }

    [Fact]
    public void A_column_the_map_never_uses_is_rejected()
    {
        var message = Errors(m =>
        {
            m.Strict(FoundgineStrictRules.UnusedColumns);
            Items(m, true, p => { Declared(p); p.Property(x => x.Legacy); });
        });

        Assert.Contains("ItemRow.Legacy is declared as a column", message);
    }

    [Fact]
    public void A_mapped_member_without_a_declaration_is_rejected()
    {
        var message = Errors(m =>
        {
            m.Strict(FoundgineStrictRules.ImplicitColumns);
            Items(m, true, p => p.ToTable("items").HasKey(x => x.Id));
        });

        Assert.Contains("ItemRow.Name is used by Item -> ItemRow but is not declared", message);
        Assert.DoesNotContain("ItemRow.Id", message);
    }

    [Fact]
    public void All_rules_together_report_every_problem_and_a_clean_model_still_builds()
    {
        var message = Errors(m =>
        {
            m.Strict(FoundgineStrictRules.All);
            Items(m, false, p => { p.ToTable("items").HasKey(x => x.Id); p.Property(x => x.Legacy); });
        });

        Assert.Contains("model member 'Note' is not mapped", message);
        Assert.Contains("ItemRow.Name is used by", message);
        Assert.Contains("ItemRow.Legacy is declared as a column", message);

        var registry = new Model(m => { m.Strict(FoundgineStrictRules.All); Items(m, true, Declared); }).Build();
        Assert.Single(registry.Entities);
    }

    // ---- connection-used columns ------------------------------------------------------

    private sealed class Writer
    {
        public int Id { get; set; }
        public List<Novel> Novels { get; set; } = [];
    }

    private sealed class Novel
    {
        public int Id { get; set; }
        public string Title { get; set; } = "";
    }

    /// <summary>Storage for <see cref="Novel"/>. <c>WriterId</c> exists only because the connection uses it as the foreign key.</summary>
    private sealed class NovelRow
    {
        public int Id { get; set; }
        public string Title { get; set; } = "";
        public int WriterId { get; set; }
    }

    private sealed class NovelMap : FoundgineEntityMap<Novel, NovelRow>
    {
        public override void Configure(FoundgineEntityMapBuilder<Novel, NovelRow> map) => map.Convention();
    }

    private static void Novels(FoundgineModelBuilder m, bool declareForeignKey)
    {
        m.Semantic<Writer>(s =>
        {
            s.ToEntity("Writers");
            s.HasRelationship(x => x.Novels).To<Novel>();
        });
        m.Semantic<Novel>(s => s.ToEntity("Novels"));
        m.Persistence<Writer>(p => p.ToTable("writers").HasKey(x => x.Id));
        m.Persistence<NovelRow>(p =>
        {
            p.ToTable("novels").HasKey(x => x.Id).Property(x => x.Title);
            if (declareForeignKey) p.Property(x => x.WriterId);
        });
        m.IdentityMap<Writer>();
        m.Configure(new NovelMap());
        m.Connection(c => c.HasRelationship<Writer, Novel>()
            .Using<Writer, NovelRow>()
            .HasForeignKey(x => x.WriterId)
            .References(x => x.Id));
    }

    [Fact]
    public void A_connection_key_without_a_declaration_is_rejected_as_implicit()
    {
        var message = Errors(m => { m.Strict(FoundgineStrictRules.ImplicitColumns); Novels(m, declareForeignKey: false); });

        Assert.Contains("NovelRow.WriterId is used by a connection but is not declared", message);
    }

    [Fact]
    public void A_column_only_a_connection_uses_is_not_reported_as_unused()
    {
        var registry = new Model(m => { m.Strict(FoundgineStrictRules.All); Novels(m, declareForeignKey: true); }).Build();

        Assert.Equal(2, registry.Entities.Count());
    }
}
