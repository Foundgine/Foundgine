package com.foundgine.providers.gateway.approvals;

import com.foundgine.runtime.PlanApproval;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Durable export approval store, shared between replicas. Each state change commits with its evidence in one
 * transaction. Apply the schema with {@code EventStoreMigrator}.
 */
public final class PostgresFoundgineGatewayExportApprovalStore implements IFoundgineGatewayExportApprovalStore {
    private final DataSource dataSource;
    private final FoundgineGatewayExportPlanCodec codec;
    private final boolean enforceDatabaseClock;

    public PostgresFoundgineGatewayExportApprovalStore(DataSource dataSource, FoundgineGatewayExportPlanCodec codec) {
        this(dataSource, codec, true);
    }

    /**
     * @param enforceDatabaseClock when true, approving and consuming also require the request to be unexpired by the
     *     database clock; disable only in tests that drive time with a fixed clock
     */
    public PostgresFoundgineGatewayExportApprovalStore(
            DataSource dataSource, FoundgineGatewayExportPlanCodec codec, boolean enforceDatabaseClock) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.enforceDatabaseClock = enforceDatabaseClock;
    }

    @Override public void create(FoundgineGatewayExportApproval approval, FoundgineGatewayApprovalEvidence evidence) {
        String payload = codec.encodePlan(approval.plan());
        transaction(c -> {
            try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO foundgine_gateway_export_approvals(handle_digest, export_id, state, version,
                        requested_by, tenant_id, approved_by, approved_at, expires_at, plan_fingerprint, plan_payload)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?)""")) {
                p.setString(1, approval.handleDigest());
                p.setString(2, approval.exportId());
                p.setString(3, name(approval.state()));
                p.setLong(4, approval.version());
                p.setString(5, approval.requestedBy());
                p.setString(6, approval.tenant());
                p.setString(7, approval.approvedBy());
                p.setObject(8, utc(approval.approvedAt()));
                p.setObject(9, utc(approval.expiresAt()));
                p.setString(10, hash(approval.plan().planFingerprint()));
                p.setString(11, payload);
                p.executeUpdate();
            }
            insertEvidence(c, evidence);
            return true;
        });
    }

    @Override public Optional<FoundgineGatewayExportApproval> find(String handleDigest) {
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement("""
                SELECT export_id, state, version, requested_by, tenant_id, approved_by, approved_at, expires_at,
                    plan_fingerprint, plan_payload
                FROM foundgine_gateway_export_approvals WHERE handle_digest=?""")) {
            p.setString(1, handleDigest);
            try (ResultSet row = p.executeQuery()) {
                if (!row.next()) return Optional.empty();
                PlanApproval plan = codec.decodePlan(row.getString(10));
                if (!hash(plan.planFingerprint()).equals(row.getString(9)))
                    throw new IllegalStateException("The stored export plan does not match its recorded fingerprint.");
                return Optional.of(new FoundgineGatewayExportApproval(handleDigest, row.getString(1), plan,
                        row.getString(4), row.getString(5), instant(row, 8),
                        FoundgineGatewayExportState.valueOf(row.getString(2).toUpperCase(Locale.ROOT)),
                        row.getString(6), instant(row, 7), row.getLong(3)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the export approval.", e);
        }
    }

    @Override public boolean tryUpdate(long expectedVersion, FoundgineGatewayExportApproval next,
            FoundgineGatewayApprovalEvidence evidence) {
        boolean live = enforceDatabaseClock && (next.state() == FoundgineGatewayExportState.APPROVED
                || next.state() == FoundgineGatewayExportState.CONSUMED);
        return transaction(c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "UPDATE foundgine_gateway_export_approvals SET state=?, version=?, approved_by=?, approved_at=? "
                            + "WHERE handle_digest=? AND version=?"
                            + (live ? " AND expires_at>clock_timestamp()" : ""))) {
                p.setString(1, name(next.state()));
                p.setLong(2, next.version());
                p.setString(3, next.approvedBy());
                p.setObject(4, utc(next.approvedAt()));
                p.setString(5, next.handleDigest());
                p.setLong(6, expectedVersion);
                if (p.executeUpdate() != 1) return false;
            }
            insertEvidence(c, evidence);
            return true;
        });
    }

    @Override public void appendEvidence(FoundgineGatewayApprovalEvidence evidence) {
        transaction(c -> {
            insertEvidence(c, evidence);
            return true;
        });
    }

    /** Deletes expired requests, whatever their state; evidence is kept. At most {@code batchSize} rows per call. */
    public int purgeExpired(Instant now, int batchSize) {
        Objects.requireNonNull(now, "now");
        if (batchSize < 1) throw new IllegalArgumentException("batchSize must be positive");
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement("""
                DELETE FROM foundgine_gateway_export_approvals WHERE handle_digest IN (
                    SELECT handle_digest FROM foundgine_gateway_export_approvals
                    WHERE expires_at<=? ORDER BY expires_at LIMIT ? FOR UPDATE SKIP LOCKED)""")) {
            p.setObject(1, utc(now));
            p.setInt(2, batchSize);
            return p.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to purge expired export approvals.", e);
        }
    }

    private interface Work {
        boolean run(Connection connection) throws SQLException;
    }

    /** Commits when the work returns true; rolls back when it returns false or throws. */
    private boolean transaction(Work work) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            boolean committed = false;
            try {
                if (!work.run(c)) return false;
                c.commit();
                committed = true;
                return true;
            } finally {
                if (!committed) c.rollback();
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Export approval transaction failed.", e);
        }
    }

    private static void insertEvidence(Connection c, FoundgineGatewayApprovalEvidence e) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("""
                INSERT INTO foundgine_gateway_export_evidence(event_id, export_id, event_type, subject, requested_by,
                    tenant_id, plan_fingerprint, occurred_at, expires_at)
                VALUES (?,?,?,?,?,?,?,?,?)""")) {
            p.setString(1, e.eventId());
            p.setString(2, e.exportId());
            p.setString(3, e.eventType());
            p.setString(4, e.subject());
            p.setString(5, e.requestedBy());
            p.setString(6, e.tenant());
            p.setString(7, hash(e.planFingerprint()));
            p.setObject(8, utc(e.occurredAt()));
            p.setObject(9, utc(e.expiresAt()));
            p.executeUpdate();
        }
    }

    // A plan fingerprint is the whole plan as text, filter and row-rule values included, so it has no length bound
    // and may be sensitive. Only its SHA-256 goes into these unencrypted columns.
    private static String hash(String fingerprint) {
        try {
            return HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(fingerprint.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String name(FoundgineGatewayExportState state) {
        String upper = state.name();
        return upper.charAt(0) + upper.substring(1).toLowerCase(Locale.ROOT);
    }

    private static OffsetDateTime utc(Instant value) {
        return value == null ? null : OffsetDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, int column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
