using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Xunit;

namespace Foundgine.Core.Semantic.Tests;

public sealed class SemanticModelFingerprintTests
{
    [Fact]
    public void Fingerprint_is_stable_when_declarations_are_reordered()
    {
        var first = BuildModel(reordered: false);
        var second = BuildModel(reordered: true);

        Assert.Equal(first.ContractFingerprint, second.ContractFingerprint);
    }

    [Fact]
    public void Fingerprint_changes_when_semantic_contract_changes()
    {
        var first = BuildModel(reordered: false);
        var changed = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .Field(x => x.Price,
                    capabilities: SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable))
            .Build();

        Assert.NotEqual(first.ContractFingerprint, changed.ContractFingerprint);
    }

    [Fact]
    public void Fingerprint_does_not_depend_on_clr_model_type_identity()
    {
        var typed = BuildModel(reordered: false);
        var untyped = new SemanticModelBuilder()
            .Entity(EntityId.Create("Product"), "Product", e => e
                .Identity(FieldId.Create("Product", "Id"), "Id")
                .Field(FieldId.Create("Product", "Name"), "Name", typeof(string))
                .Field(FieldId.Create("Product", "Price"), "Price", typeof(decimal)))
            .Build();

        Assert.Equal(typed.ContractFingerprint, untyped.ContractFingerprint);
    }


    [Fact]
    public void Semantic_model_version_is_the_contract_fingerprint()
    {
        var model = BuildModel(false);

        var version = SemanticVersionSet.For(model);

        Assert.Equal($"sha256:{model.ContractFingerprint}", version.SemanticModelVersion);
    }

    [Fact]
    public void Fingerprint_changes_when_alias_changes()
    {
        var first = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .FieldAlias(x => x.Name, "DisplayName"))
            .Build();
        var changed = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .FieldAlias(x => x.Name, "ProductName"))
            .Build();

        Assert.NotEqual(first.ContractFingerprint, changed.ContractFingerprint);
        Assert.NotEqual(SemanticVersionSet.For(first).SemanticModelVersion,
            SemanticVersionSet.For(changed).SemanticModelVersion);
    }

    [Fact]
    public void Fingerprint_changes_when_only_the_declared_alias_weight_changes()
    {
        // Alias weight is security-relevant evidence, not decorative metadata.
        // A contract that only relaxes/tightens a declared alias weight is a
        // different contract and must not silently share a fingerprint with
        // the original — otherwise an audit trail keyed on ContractFingerprint
        // could not distinguish "Vendor is weight-90 evidence for Supplier"
        // from "Vendor is weight-40 evidence for Supplier".
        var first = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .FieldAlias(x => x.Name, "DisplayName", 90))
            .Build();
        var changed = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .FieldAlias(x => x.Name, "DisplayName", 40))
            .Build();

        Assert.NotEqual(first.ContractFingerprint, changed.ContractFingerprint);
    }

    [Fact]
    public void Fingerprint_is_unaffected_by_unweighted_vs_weighted_alias_of_the_same_name()
    {
        // An alias with no declared weight is a different declaration from
        // the same alias name with a weight, so the fingerprint must still
        // distinguish them even though only the weight component differs.
        var unweighted = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .FieldAlias(x => x.Name, "DisplayName"))
            .Build();
        var weighted = new SemanticModelBuilder()
            .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
                .Identity(x => x.Id)
                .Field(x => x.Name)
                .FieldAlias(x => x.Name, "DisplayName", 50))
            .Build();

        Assert.NotEqual(unweighted.ContractFingerprint, weighted.ContractFingerprint);
    }

    [Fact]
    public void Fingerprint_is_lowercase_sha256()
    {
        var fingerprint = BuildModel(false).ContractFingerprint;

        Assert.Equal(64, fingerprint.Length);
        Assert.Matches("^[0-9a-f]{64}$", fingerprint);
    }

    // Same simple name, different members: the members are part of the contract.
    public static class EnumBase { public enum Status { Open, Closed } }
    public static class EnumAdded { public enum Status { Open, Closed, Archived } }
    public static class EnumRenamed { public enum Status { Open, Shut } }
    public static class EnumReordered { public enum Status { Closed, Open } }

    [Fact]
    public void Fingerprint_changes_when_an_enum_member_is_added_or_renamed()
    {
        var baseline = EnumModel<EnumBase.Status>().ContractFingerprint;

        Assert.NotEqual(baseline, EnumModel<EnumAdded.Status>().ContractFingerprint);
        Assert.NotEqual(baseline, EnumModel<EnumRenamed.Status>().ContractFingerprint);
    }

    [Fact]
    public void Fingerprint_is_stable_when_enum_members_are_reordered()
    {
        Assert.Equal(EnumModel<EnumBase.Status>().ContractFingerprint, EnumModel<EnumReordered.Status>().ContractFingerprint);
    }

    [Fact]
    public void Fingerprint_sees_enum_members_inside_arrays()
    {
        Assert.NotEqual(EnumArrayModel<EnumBase.Status>().ContractFingerprint, EnumArrayModel<EnumAdded.Status>().ContractFingerprint);
    }

    [Fact]
    public void Enum_fingerprint_does_not_depend_on_clr_model_type_identity()
    {
        var typed = EnumModel<EnumBase.Status>();
        var untyped = new SemanticModelBuilder()
            .Entity(EntityId.Create("Product"), "Product", e => e
                .Identity(FieldId.Create("Product", "Id"), "Id")
                .Field(FieldId.Create("Product", "Name"), "Name", typeof(string))
                .Field(FieldId.Create("Product", "Status"), "Status", typeof(EnumBase.Status)))
            .Build();

        Assert.Equal(typed.ContractFingerprint, untyped.ContractFingerprint);
    }

    [Fact]
    public void Semantic_enum_type_keeps_distinct_ordinal_members_and_compares_by_value()
    {
        var type = new SemanticType.Enum("Status", ["b", "a", "b", "C"]);

        Assert.Equal(["C", "a", "b"], type.Members);
        Assert.Equal(type, new SemanticType.Enum("Status", ["C", "b", "a"]));
        Assert.NotEqual(type, new SemanticType.Enum("Status", ["C", "a"]));
        Assert.Equal(["Closed", "Open"], ((SemanticType.Enum)SemanticType.FromClrType(typeof(EnumBase.Status))).Members);
    }

    /// <summary>Numerically equal bounds print the same text whatever their scale, as the Java encoder does.</summary>
    [Fact]
    public void Fingerprint_ignores_decimal_scale_in_constraints()
    {
        Assert.Equal(RangeModel(1.50m, 100m).ContractFingerprint, RangeModel(1.5m, 1E+2m).ContractFingerprint);
        Assert.NotEqual(RangeModel(1.5m, 100m).ContractFingerprint, RangeModel(1.5m, 10m).ContractFingerprint);
    }

    private static SemanticModel RangeModel(decimal min, decimal max) => new SemanticModelBuilder()
        .Entity<TestProduct>(EntityId.Create("Product"), "Product", e => e
            .Identity(x => x.Id)
            .Field(x => x.Price)
            .Constraint(x => x.Price, SemanticConstraint.Range(min, max)))
        .Build();

    private static SemanticModel EnumModel<TStatus>() where TStatus : struct, System.Enum => new SemanticModelBuilder()
        .Entity<EnumProduct<TStatus>>(EntityId.Create("Product"), "Product", e => e
            .Identity(x => x.Id)
            .Field(x => x.Name)
            .Field(x => x.Status))
        .Build();

    private static SemanticModel EnumArrayModel<TStatus>() where TStatus : struct, System.Enum => new SemanticModelBuilder()
        .Entity<EnumHistory<TStatus>>(EntityId.Create("Product"), "Product", e => e
            .Identity(x => x.Id)
            .Field(x => x.History))
        .Build();

    private sealed class EnumProduct<TStatus> where TStatus : struct, System.Enum
    {
        public int Id { get; init; }
        public string? Name { get; init; }
        public TStatus Status { get; init; }
    }

    private sealed class EnumHistory<TStatus> where TStatus : struct, System.Enum
    {
        public int Id { get; init; }
        public TStatus[] History { get; init; } = [];
    }

    /// <summary>Cross-SDK golden value. The Java test <c>crossSdkGoldenFingerprint</c> builds the same model and pins the same hash.
    /// Java treats every non-primitive as nullable, so the nullable scalars here are <c>T?</c> (Java wrapper types);
    /// <c>Quantity</c> is the one non-null field (Java <c>int</c>). The enum is named <c>Status</c> in both SDKs and its name is part of
    /// the fingerprint, so do not rename it. Change this only with a deliberate contract version bump (see docs/SEMANTIC-MODEL-VERSIONING.md).</summary>
    [Fact]
    public void Cross_sdk_golden_fingerprint_is_pinned()
    {
        var price = FieldId.Create("Product", "Price");
        var model = new SemanticModelBuilder().Entity(EntityId.Create("Product"), "Product", e => e
            .Identity(FieldId.Create("Product", "Id"), "Id")
            .Field(FieldId.Create("Product", "Name"), "Name", typeof(string))
            .Field(price, "Price", typeof(decimal?), null, SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable)
            .Field(FieldId.Create("Product", "Status"), "Status", typeof(Status?))
            .Field(FieldId.Create("Product", "Active"), "Active", typeof(bool?))
            .Field(FieldId.Create("Product", "CreatedAt"), "CreatedAt", typeof(DateTime?))
            .Field(FieldId.Create("Product", "Quantity"), "Quantity", typeof(int))
            .Field(FieldId.Create("Product", "Tags"), "Tags", typeof(string[]))
            .Constraint(price, SemanticConstraint.Range(1.5m, 100m))
            .FieldAlias(FieldId.Create("Product", "Name"), "DisplayName", 90)
            .FieldAlias(FieldId.Create("Product", "Name"), "Title")).Build();

        Assert.Equal("6016e2b8aa95a00cc9c875b2ee5addd5440bd8bf66a5cae36eb2b7165c93bf32", model.ContractFingerprint);
    }

    public enum Status { Open, Closed }

    private static SemanticModel BuildModel(bool reordered) => new SemanticModelBuilder()
        .Entity<TestProduct>(EntityId.Create("Product"), "Product", e =>
        {
            e.Identity(x => x.Id);
            if (reordered)
            {
                e.Field(x => x.Price);
                e.Field(x => x.Name);
            }
            else
            {
                e.Field(x => x.Name);
                e.Field(x => x.Price);
            }
        })
        .Build();

    private sealed class TestProduct
    {
        public int Id { get; init; }
        public string? Name { get; init; }
        public decimal Price { get; init; }
    }

    private sealed class NullableProduct
    {
        public int Id { get; init; }
        public string? Name { get; init; }
    }

    private sealed class NonNullableProduct
    {
        public int Id { get; init; }
        public string Name { get; init; } = "";
    }
}
