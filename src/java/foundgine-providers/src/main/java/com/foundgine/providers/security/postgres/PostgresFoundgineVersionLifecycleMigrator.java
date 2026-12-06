package com.foundgine.providers.security.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import javax.sql.DataSource;

/** Creates the durable tables required by {@link PostgresFoundgineVersionLifecycleCoordinator}. */
public final class PostgresFoundgineVersionLifecycleMigrator {
    private PostgresFoundgineVersionLifecycleMigrator() {}
    public static void apply(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        try (Connection c=dataSource.getConnection(); Statement s=c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS foundgine_version_lifecycle (version_key VARCHAR(256) PRIMARY KEY, state VARCHAR(16) NOT NULL CHECK (state IN ('ACTIVE','RETIRING','RETIRED')), fencing_epoch BIGINT NOT NULL CHECK (fencing_epoch > 0))");
            s.execute("CREATE TABLE IF NOT EXISTS foundgine_version_lifecycle_lease (version_key VARCHAR(256) NOT NULL REFERENCES foundgine_version_lifecycle(version_key) ON DELETE CASCADE, lease_id VARCHAR(512) NOT NULL, fencing_epoch BIGINT NOT NULL CHECK (fencing_epoch > 0), expires_at TIMESTAMPTZ NOT NULL, PRIMARY KEY (version_key, lease_id))");
            s.execute("CREATE INDEX IF NOT EXISTS ix_foundgine_version_lifecycle_lease_expiry ON foundgine_version_lifecycle_lease (version_key, expires_at)");
        } catch (SQLException e) { throw new IllegalStateException("Could not apply PostgreSQL version lifecycle schema.",e); }
    }
}
