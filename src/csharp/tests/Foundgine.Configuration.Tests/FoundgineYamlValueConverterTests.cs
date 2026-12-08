using System;
using System.Globalization;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

public sealed class FoundgineYamlValueConverterTests
{
    [Fact]
    public void ConvertsValidSourceValuesToSemanticTypes()
    {
        Assert.Equal(42, Convert("42", "int32"));
        Assert.Equal(3L, Convert(3.0d, "int64"));
        Assert.Equal(12.50m, Convert("12.50", "decimal"));
        Assert.Equal(true, Convert("TRUE", "boolean"));
        Assert.Equal(Guid.Parse("3f2504e0-4f89-11d3-9a0c-0305e82c3301"), Convert("3F2504E0-4F89-11D3-9A0C-0305E82C3301", "uuid"));
        Assert.Equal(new DateOnly(2026, 12, 9), Convert("2026-12-09", "date"));
        Assert.Equal(new DateTimeOffset(2026, 12, 8, 21, 0, 0, TimeSpan.Zero), Convert("2026-12-09T10:00:00+13:00", "datetime"));
        Assert.Equal(new byte[] { 1, 2, 3 }, Convert("AQID", "binary"));
        Assert.Equal("1.5", Convert(1.5m, "string"));
        Assert.Null(FoundgineYamlValueConverter.Convert(null, "string", true, "Customer.Email"));
    }

    [Theory]
    [InlineData(2147483648L, "int32")]
    [InlineData(3.5d, "int64")]
    [InlineData("abc", "decimal")]
    [InlineData("yes", "boolean")]
    [InlineData("not-a-guid", "uuid")]
    [InlineData("09/12/2026", "date")]
    [InlineData("2026-12-09T10:00:00", "datetime")]
    [InlineData("NaN", "float64")]
    [InlineData("%%%", "binary")]
    [InlineData(null, "string")]
    public void RejectsLossyOrMalformedValuesWithoutEchoingThem(object? value, string type)
    {
        var failure = Assert.Throws<FoundgineYamlConversionException>(() =>
            FoundgineYamlValueConverter.Convert(value, type, false, "Customer.Field"));
        Assert.Equal("Customer.Field", failure.Path);
        if (value is string text) Assert.DoesNotContain(text, failure.Message, StringComparison.Ordinal);
    }

    private static object? Convert(object value, string type) =>
        FoundgineYamlValueConverter.Convert(value, type, false, "Customer.Field");
}
