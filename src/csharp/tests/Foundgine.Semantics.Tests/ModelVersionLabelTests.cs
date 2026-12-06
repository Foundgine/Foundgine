using Foundgine.Core.Semantic;
using Foundgine.Runtime;
using Foundgine.Runtime.Semantics;
using Xunit;

namespace Foundgine.Core.Semantic.Tests;

public sealed class ModelVersionLabelTests
{
    [Theory]
    [InlineData("v1", "v1")]
    [InlineData("V1", "V1")]
    [InlineData("2026-12", "2026-12")]
    [InlineData("release_1.2", "release_1.2")]
    [InlineData("a", "a")]
    [InlineData("  v1  ", "v1")]
    public void Valid_labels_are_accepted_and_surrounding_spaces_are_removed(string label, string expected)
    {
        Assert.Equal(expected, ModelVersionLabel.Normalize(label));
        Assert.True(ModelVersionLabel.TryNormalize(label, out var normalized));
        Assert.Equal(expected, normalized);
    }

    [Fact]
    public void A_label_of_the_maximum_length_is_accepted_and_one_more_is_not()
    {
        var max = new string('x', ModelVersionLabel.MaxLength);

        Assert.Equal(max, ModelVersionLabel.Normalize(max));
        Assert.Throws<ArgumentException>(() => ModelVersionLabel.Normalize(max + "x"));
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("-v1")]
    [InlineData(".v1")]
    [InlineData("_v1")]
    [InlineData("v 1")]
    [InlineData("v\n1")]
    [InlineData("v1\t")]
    [InlineData("\tv1")]
    [InlineData(" v1")]
    [InlineData("vé1")]
    [InlineData("v１")]
    [InlineData("vİ")]
    [InlineData("v/1")]
    [InlineData("v:1")]
    [InlineData("../v1")]
    [InlineData("v1;v2")]
    public void Labels_outside_the_ascii_rule_are_rejected(string label)
    {
        Assert.Throws<ArgumentException>(() => ModelVersionLabel.Normalize(label));
        Assert.False(ModelVersionLabel.TryNormalize(label, out var normalized));
        Assert.Equal(string.Empty, normalized);
    }

    [Fact]
    public void Null_is_rejected()
    {
        Assert.Throws<ArgumentNullException>(() => ModelVersionLabel.Normalize(null));
        Assert.False(ModelVersionLabel.TryNormalize(null, out _));
    }

    [Fact]
    public void Every_entry_point_applies_the_same_rule()
    {
        var model = new SemanticModelBuilder().Build();
        var options = new FoundgineOptions();

        Assert.Throws<ArgumentException>(() => model.WithVersionLabel("v 1"));
        Assert.Throws<ArgumentException>(() => options.AddModel("vé1", model));
        Assert.Throws<ArgumentException>(() => options.AddModel("v/1", model, isDefault: true));
        Assert.Throws<ArgumentException>(() => new FoundgineModelCatalog([("v 1", model)], "v 1"));
        Assert.Throws<ArgumentException>(() => new FoundgineModelCatalog([("v1", model)], "v 1"));

        var catalog = new FoundgineModelCatalog([("v1", model)], "v1");
        Assert.Throws<ArgumentException>(() => catalog.Get("vé1"));
        Assert.Equal("v1", catalog.Get(" v1 ").Label);
    }

    [Fact]
    public void Options_normalize_the_label_before_detecting_duplicates()
    {
        var model = new SemanticModelBuilder().Build();
        var options = new FoundgineOptions().AddModel(" v1 ", model, isDefault: true);

        // " v1 " was registered as "v1", so "V1" is a case-insensitive duplicate.
        Assert.Throws<InvalidOperationException>(() => options.AddModel("V1", model));
    }
}
