using Foundgine.Providers.Storage.Sql;
using Xunit;

namespace Foundgine.Sql.Tests;

public sealed class SqlResultShapeTests
{
    [Fact]
    public void Accepts_exact_authorized_projection()
    {
        SqlExecutionProvider.ValidateResultShape(["id", "name"], ["id", "name"]);
    }

    [Fact]
    public void Rejects_unexpected_result_column()
    {
        var error = Assert.Throws<InvalidOperationException>(() =>
            SqlExecutionProvider.ValidateResultShape(["id"], ["id", "secret"]));
        Assert.Contains("Unexpected", error.Message);
    }

    [Fact]
    public void Rejects_missing_result_column()
    {
        var error = Assert.Throws<InvalidOperationException>(() =>
            SqlExecutionProvider.ValidateResultShape(["id", "name"], ["id"]));
        Assert.Contains("Missing", error.Message);
    }

    [Fact]
    public void Rejects_duplicate_authorized_projection_alias()
    {
        Assert.Throws<InvalidOperationException>(() =>
            SqlExecutionProvider.ValidateResultShape(["id", "id"], ["id", "id"]));
    }

    [Fact]
    public void Rejects_duplicate_result_alias()
    {
        Assert.Throws<InvalidOperationException>(() =>
            SqlExecutionProvider.ValidateResultShape(["id"], ["id", "id"]));
    }
}
