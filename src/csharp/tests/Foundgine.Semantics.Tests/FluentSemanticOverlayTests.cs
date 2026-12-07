using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Core.Semantic.Metadata;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>
/// The hand-authored semantic overlay can be declared inside the fluent model chain (<c>IdentityMap&lt;T&gt;(body)</c> /
/// <c>SemanticOverlay</c>) and travels with the metadata, so <c>FromMetadata()</c> applies it without a second step.
/// </summary>
public sealed class FluentSemanticOverlayTests
{
    private sealed class Product
    {
        public int Id { get; set; }
        public string Sku { get; set; } = "";
        public decimal SafetyStock { get; set; }
        public List<Part> Parts { get; set; } = [];
    }

    private sealed class Part
    {
        public int Id { get; set; }
        public int ProductId { get; set; }
    }

    private sealed class Plain
    {
        public int Id { get; set; }
    }

    private sealed class Model(Action<FoundgineModelBuilder> configure) : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model) => configure(model);
    }

    private static SemanticEntity Entity(SemanticModel model, string name) =>
        model.Entities.Single(e => string.Equals(e.Name, name, StringComparison.OrdinalIgnoreCase));

    [Fact]
    public void IdentityMap_with_a_body_overlays_aliases_and_constraints_onto_the_discovered_model()
    {
        var registry = new Model(m => m
            .IdentityMap<Product>(e => e
                .Aliases("Item", "Item2")
                .Identity(x => x.Id)
                .Field(x => x.Sku)
                .FieldAlias(x => x.Sku, "PartNumber")
                .Constraint(x => x.Sku, SemanticConstraint.Pattern("^[A-Z0-9-]{3,32}$"))
                .Field(x => x.SafetyStock, capabilities: SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable)
                .Constraint(x => x.SafetyStock, SemanticConstraint.Range(minimum: 0m)))).Build();

        var product = Entity(registry.FromMetadata().Build(), "Product");

        Assert.Contains(product.EffectiveAliases, a => a.Name == "Item");
        Assert.Contains(product.EffectiveAliases, a => a.Name == "Item2");
        var sku = product.Fields.Single(f => f.Name == "Sku");
        Assert.Contains(sku.EffectiveAliases, a => a.Name == "PartNumber");
        Assert.Contains(sku.EffectiveConstraints, c => c.Kind == SemanticConstraintKind.Pattern);
        var stock = product.Fields.Single(f => f.Name == "SafetyStock");
        Assert.True(stock.Capabilities.HasFlag(SemanticFieldCapabilities.Writable));
        Assert.Contains(stock.EffectiveConstraints, c => c.Kind == SemanticConstraintKind.Range);
    }

    [Fact]
    public void The_overlay_keeps_the_structural_identity_of_the_discovered_entity()
    {
        var registry = new Model(m => m
            .IdentityMap<Product>(e => e.Identity(x => x.Id).Field(x => x.Sku))).Build();

        var discovered = registry.Discover();
        var merged = registry.FromMetadata().Build();

        Assert.Equal(Entity(discovered, "Product").Id, Entity(merged, "Product").Id);
        Assert.Equal(
            Entity(discovered, "Product").Fields.Single(f => f.Name == "Sku").Id,
            Entity(merged, "Product").Fields.Single(f => f.Name == "Sku").Id);
    }

    [Fact]
    public void Entity_name_follows_ToEntity_declared_anywhere_in_the_model()
    {
        var registry = new Model(m => m
            .SemanticOverlay<Product>(e => e.Aliases("Goods").Identity(x => x.Id))
            .Semantic<Product>(s => s.ToEntity("Item"))
            .IdentityMap<Product>()).Build();

        var model = registry.FromMetadata().Build();

        Assert.DoesNotContain(model.Entities, e => e.Name == "Product");
        Assert.Contains(Entity(model, "Item").EffectiveAliases, a => a.Name == "Goods");
    }

    [Fact]
    public void An_explicit_entity_name_wins()
    {
        var registry = new Model(m => m
            .Semantic<Product>(s => s.ToEntity("Item"))
            .IdentityMap<Product>(e => e.Aliases("Goods").Identity(x => x.Id), entityName: "Item")).Build();

        Assert.Contains(Entity(registry.FromMetadata().Build(), "Item").EffectiveAliases, a => a.Name == "Goods");
    }

    [Fact]
    public void Relationships_between_overlaid_entities_are_typed_and_use_derived_ids()
    {
        var registry = new Model(m => m
            .IdentityMap<Product>(e => e
                .Identity(x => x.Id)
                .Relationship("parts", x => x.Id, (Part p) => p.ProductId, EntityId.Create("Part"), RelationshipCardinality.Many))
            .IdentityMap<Part>(e => e.Identity(x => x.Id))).Build();

        var model = registry.FromMetadata().Build();

        var parts = Entity(model, "Product").Relationships.Single(r => r.Name == "parts");
        Assert.Equal(Entity(model, "Part").Id, parts.Target);
        Assert.Equal(RelationshipCardinality.Many, parts.Cardinality);
    }

    [Fact]
    public void A_body_for_several_entities_can_be_declared_at_once()
    {
        var registry = new Model(m => m
            .IdentityMap<Product>()
            .IdentityMap<Part>()
            .SemanticOverlay(overlay => overlay
                .Entity<Product>(EntityId.Create("Product"), "Product", e => e.Aliases("Item").Identity(x => x.Id))
                .Entity<Part>(EntityId.Create("Part"), "Part", e => e.Aliases("Component").Identity(x => x.Id)))).Build();

        var model = registry.FromMetadata().Build();

        Assert.Contains(Entity(model, "Product").EffectiveAliases, a => a.Name == "Item");
        Assert.Contains(Entity(model, "Part").EffectiveAliases, a => a.Name == "Component");
    }

    [Fact]
    public void Declaring_the_overlay_of_one_entity_twice_is_rejected_with_a_clear_message()
    {
        var model = new Model(m => m
            .IdentityMap<Product>(e => e.Identity(x => x.Id))
            .SemanticOverlay<Product>(e => e.Identity(x => x.Id)));

        var error = Assert.Throws<InvalidOperationException>(() => model.Build());

        Assert.Contains("'Product'", error.Message);
        Assert.Contains("more than once", error.Message);
    }

    [Fact]
    public void A_model_without_overlays_is_unchanged_and_carries_none()
    {
        var registry = new Model(m => m.IdentityMap<Plain>()).Build();

        Assert.Empty(registry.SemanticOverlays);
        Assert.Empty(Entity(registry.FromMetadata().Build(), "Plain").EffectiveAliases);
    }

    [Fact]
    public void BuildInto_carries_the_overlay_into_an_existing_registry()
    {
        var existing = new MetadataRegistry();
        new Model(m => m.IdentityMap<Product>(e => e.Aliases("Item").Identity(x => x.Id))).BuildInto(existing);

        Assert.Single(existing.SemanticOverlays);
        Assert.Contains(Entity(existing.FromMetadata().Build(), "Product").EffectiveAliases, a => a.Name == "Item");
    }

    [Fact]
    public void The_overlay_is_part_of_the_contract_fingerprint()
    {
        var without = new Model(m => m.IdentityMap<Product>()).Build().FromMetadata().Build();
        var with = new Model(m => m.IdentityMap<Product>(e => e.Aliases("Item").Identity(x => x.Id))).Build().FromMetadata().Build();

        Assert.NotEqual(
            without.Freeze().CreateSnapshot().ContractFingerprint,
            with.Freeze().CreateSnapshot().ContractFingerprint);
    }
}
