using Npgsql;

namespace Foundgine.Providers.Security.Versioning.Postgres;

/// <summary>Creates the durable PostgreSQL schema used by the version lifecycle coordinator.</summary>
public static class PostgresFoundgineVersionLifecycleMigrator
{
    public static void Apply(NpgsqlDataSource dataSource)
    {
        ArgumentNullException.ThrowIfNull(dataSource);
        using var connection = dataSource.OpenConnection();
        using var command = connection.CreateCommand();
        command.CommandText = """
            CREATE TABLE IF NOT EXISTS foundgine_version_lifecycle (
                version_key VARCHAR(256) PRIMARY KEY,
                state VARCHAR(16) NOT NULL CHECK (state IN ('ACTIVE','RETIRING','RETIRED')),
                fencing_epoch BIGINT NOT NULL CHECK (fencing_epoch > 0));
            CREATE TABLE IF NOT EXISTS foundgine_version_lifecycle_lease (
                version_key VARCHAR(256) NOT NULL REFERENCES foundgine_version_lifecycle(version_key) ON DELETE CASCADE,
                lease_id VARCHAR(512) NOT NULL,
                fencing_epoch BIGINT NOT NULL CHECK (fencing_epoch > 0),
                expires_at TIMESTAMPTZ NOT NULL,
                PRIMARY KEY (version_key, lease_id));
            CREATE INDEX IF NOT EXISTS ix_foundgine_version_lifecycle_lease_expiry
                ON foundgine_version_lifecycle_lease (version_key, expires_at);
            """;
        command.ExecuteNonQuery();
    }
}
