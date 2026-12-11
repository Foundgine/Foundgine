using Foundgine.Providers.Kafka;
using Npgsql;
using Testcontainers.PostgreSql;
using Xunit;

namespace Foundgine.Kafka.Tests;

/// <summary>Runs the real guard trigger against PostgreSQL, using the same upsert shape the Debezium JDBC sink issues.</summary>
public sealed class CdcVersionGuardIntegrationTests : IAsyncLifetime
{
    // Built lazily: constructing the container needs a Docker endpoint, and the facts below are skipped when there is none.
    private PostgreSqlContainer _postgres = null!;
    private NpgsqlDataSource _admin = null!;
    private NpgsqlDataSource _sink = null!;
    private static readonly FoundgineCdcEntityMapping Mapping =
        new("Warehouse", "public", "warehouse", "id", "row_version", ["name"], TenantColumn: "tenant_id");

    public async Task InitializeAsync()
    {
        if (!DockerFactAttribute.DockerAvailable) return; // facts are skipped; nothing to start
        _postgres = new PostgreSqlBuilder()
            .WithImage("postgres:17.11-alpine").WithDatabase("foundgine").WithUsername("foundgine").WithPassword("foundgine").Build();
        await _postgres.StartAsync();
        _admin = NpgsqlDataSource.Create(_postgres.GetConnectionString());
        await Exec(_admin, """
            CREATE TABLE warehouse (id uuid PRIMARY KEY, tenant_id text NOT NULL, row_version bigint NOT NULL, name text);
            CREATE ROLE foundgine_sync LOGIN PASSWORD 'sync';
            GRANT ALL ON warehouse TO foundgine_sync;
            """);
        await FoundgineCdcVersionGuard.ApplyAsync(_admin, [Mapping], "foundgine_sync");
        await FoundgineCdcVersionGuard.ApplyAsync(_admin, [Mapping], "foundgine_sync"); // idempotent
        var b = new NpgsqlConnectionStringBuilder(_postgres.GetConnectionString()) { Username = "foundgine_sync", Password = "sync" };
        _sink = NpgsqlDataSource.Create(b.ConnectionString);
    }

    public async Task DisposeAsync()
    {
        if (_sink is not null) await _sink.DisposeAsync();
        if (_admin is not null) await _admin.DisposeAsync();
        if (_postgres is not null) await _postgres.DisposeAsync();
    }

    private static async Task Exec(NpgsqlDataSource ds, string sql, params (string, object)[] ps)
    {
        await using var c = ds.CreateCommand(sql);
        foreach (var (n, v) in ps) c.Parameters.AddWithValue(n, v);
        await c.ExecuteNonQueryAsync();
    }

    private static Task SinkUpsert(NpgsqlDataSource ds, Guid id, long version, string name) => Exec(ds, """
        INSERT INTO warehouse (id, tenant_id, row_version, name) VALUES (@id, 't1', @v, @n)
        ON CONFLICT (id) DO UPDATE SET tenant_id = EXCLUDED.tenant_id, row_version = EXCLUDED.row_version, name = EXCLUDED.name;
        """, ("id", id), ("v", version), ("n", name));

    private async Task<(long Version, string Name)> Read(Guid id)
    {
        await using var c = _admin.CreateCommand("SELECT row_version, name FROM warehouse WHERE id = @id");
        c.Parameters.AddWithValue("id", id);
        await using var r = await c.ExecuteReaderAsync();
        Assert.True(await r.ReadAsync());
        return (r.GetInt64(0), r.GetString(1));
    }

    [DockerFact]
    public async Task Sink_role_cannot_overwrite_with_an_older_or_equal_version()
    {
        var id = Guid.NewGuid();
        await SinkUpsert(_sink, id, 1, "v1");
        await SinkUpsert(_sink, id, 3, "v3");
        await SinkUpsert(_sink, id, 2, "stale");      // reordered
        await SinkUpsert(_sink, id, 3, "replay");     // redelivered
        Assert.Equal((3L, "v3"), await Read(id));
        await SinkUpsert(_sink, id, 4, "v4");
        Assert.Equal((4L, "v4"), await Read(id));
    }

    [DockerFact]
    public async Task Other_roles_are_not_guarded()
    {
        var id = Guid.NewGuid();
        await SinkUpsert(_admin, id, 5, "local");
        await SinkUpsert(_admin, id, 5, "local-edit-same-version");
        Assert.Equal((5L, "local-edit-same-version"), await Read(id));
    }
}
