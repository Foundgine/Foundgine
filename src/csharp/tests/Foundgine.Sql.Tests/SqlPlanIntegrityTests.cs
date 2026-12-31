using Foundgine.Core.Abstractions;
using Foundgine.Providers.Storage.Sql;
using Xunit;

namespace Foundgine.Sql.Tests;

public sealed class SqlPlanIntegrityTests
{
    [Fact]
    public void Dispatch_integrity_seal_rejects_changed_sql()
    {
        var plan = new SqlPlan(
            "SELECT \"t1\".\"id\" FROM \"Customer\" \"t1\"",
            [new SqlColumnBinding("id", new EntityId(1), new FieldId(1), "id", 1)]);

        plan.EnsureIntegrity();
        var altered = plan with { CommandText = "SELECT * FROM \"Customer\" \"t1\"" };

        Assert.Throws<InvalidOperationException>(() => altered.EnsureIntegrity());
    }

    [Fact]
    public void Dispatch_integrity_seal_rejects_changed_projection_metadata()
    {
        var plan = new SqlPlan(
            "SELECT \"t1\".\"id\" FROM \"Customer\" \"t1\"",
            [new SqlColumnBinding("id", new EntityId(1), new FieldId(1), "id", 1)]);
        var altered = plan with
        {
            Columns = [new SqlColumnBinding("secret", new EntityId(1), new FieldId(2), "secret", 1)]
        };

        Assert.Throws<InvalidOperationException>(() => altered.EnsureIntegrity());
    }
}
