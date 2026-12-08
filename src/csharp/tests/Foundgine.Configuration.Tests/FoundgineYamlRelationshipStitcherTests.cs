using System;
using System.Collections.Generic;
using System.Linq;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

public sealed class FoundgineYamlRelationshipStitcherTests
{
    private static readonly Guid Ada = Guid.Parse("11111111-1111-1111-1111-111111111111");
    private static readonly Guid Bob = Guid.Parse("22222222-2222-2222-2222-222222222222");

    private static IReadOnlyDictionary<string, object?> Row(params (string Key, object? Value)[] values) =>
        values.ToDictionary(x => x.Key, x => x.Value, StringComparer.Ordinal);

    [Fact]
    public void ManyRelationshipAttachesMatchingChildrenAndNeverMatchesNullKeys()
    {
        var customers = new[] { Row(("Id", Ada)), Row(("Id", Bob)), Row(("Id", null)) };
        var orders = new[] { Row(("Id", 1), ("CustomerId", Ada)), Row(("Id", 2), ("CustomerId", Ada)), Row(("Id", 3), ("CustomerId", null)) };
        var relationship = new IntegrationRelationshipMetadata("Orders", "Order", true, "Id", "CustomerId");
        var stitched = FoundgineYamlRelationshipStitcher.Stitch(customers, orders, relationship);
        Assert.Equal(2, ((IReadOnlyList<IReadOnlyDictionary<string, object?>>)stitched[0]["Orders"]!).Count);
        Assert.Empty((IReadOnlyList<IReadOnlyDictionary<string, object?>>)stitched[1]["Orders"]!);
        Assert.Empty((IReadOnlyList<IReadOnlyDictionary<string, object?>>)stitched[2]["Orders"]!);
        Assert.False(customers[0].ContainsKey("Orders"));
    }

    [Fact]
    public void OneRelationshipAttachesSingleRowOrNullAndFailsClosedWhenAmbiguous()
    {
        var orders = new[] { Row(("Id", 1), ("CustomerId", Ada)), Row(("Id", 2), ("CustomerId", Bob)) };
        var relationship = new IntegrationRelationshipMetadata("Customer", "Customer", false, "CustomerId", "Id");
        var one = FoundgineYamlRelationshipStitcher.Stitch(orders, new[] { Row(("Id", Ada), ("Name", "Ada")) }, relationship);
        Assert.Equal("Ada", ((IReadOnlyDictionary<string, object?>)one[0]["Customer"]!)["Name"]);
        Assert.Null(one[1]["Customer"]);

        var duplicate = new[] { Row(("Id", Ada)), Row(("Id", Ada)) };
        Assert.Throws<InvalidOperationException>(() => FoundgineYamlRelationshipStitcher.Stitch(orders, duplicate, relationship));
    }
}
