package com.foundgine.providers.recovery.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import javax.sql.DataSource;

/** Creates the shared PostgreSQL schema for the durable mutation execution ledger. */
public final class PostgresMutationExecutionLedgerMigrator {
    private PostgresMutationExecutionLedgerMigrator() {}
    public static void apply(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS foundgine_mutation_execution_ledger ("
                    + "identity_key VARCHAR(64) PRIMARY KEY, request_id VARCHAR(128) NOT NULL UNIQUE, "
                    + "record_version BIGINT NOT NULL CHECK (record_version > 0), "
                    + "state VARCHAR(16) NOT NULL CHECK (state IN ('STARTED','COMMITTED','ABORTED','IN_DOUBT')), "
                    + "started_at TIMESTAMPTZ NOT NULL, audit_acknowledged BOOLEAN NOT NULL, record_json TEXT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS foundgine_mutation_recovery_lease ("
                    + "request_id VARCHAR(128) PRIMARY KEY REFERENCES foundgine_mutation_execution_ledger(request_id) ON DELETE CASCADE, "
                    + "owner_id VARCHAR(128) NOT NULL, lease_epoch BIGINT NOT NULL CHECK (lease_epoch > 0), expires_at TIMESTAMPTZ NOT NULL)");
            s.execute("CREATE INDEX IF NOT EXISTS ix_foundgine_mutation_ledger_unresolved "
                    + "ON foundgine_mutation_execution_ledger (started_at) "
                    + "WHERE state IN ('STARTED','IN_DOUBT') OR (state='COMMITTED' AND audit_acknowledged=FALSE)");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not apply PostgreSQL mutation execution ledger schema.", e);
        }
    }
}
