package com.foundgine.providers.recovery.postgres;

import com.foundgine.runtime.recovery.IMutationExecutionLedger;
import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionRecordJson;
import com.foundgine.runtime.recovery.MutationExecutionState;
import com.foundgine.runtime.recovery.MutationLedgerException;
import com.foundgine.runtime.recovery.IMutationRecoveryLeaseStore;
import com.foundgine.runtime.recovery.IMutationRecoveryLeaseStore.RecoveryLease;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Cluster-shared mutation ledger. PostgreSQL uniqueness and compare-and-set updates coordinate concurrent replicas;
 * intent records are committed before provider dispatch. Database failures fail closed.
 */
public final class PostgresMutationExecutionLedger implements IMutationExecutionLedger, IMutationRecoveryLeaseStore {
    private final DataSource dataSource;
    public PostgresMutationExecutionLedger(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }


    @Override public Optional<RecoveryLease> tryAcquireRecoveryLease(String requestId, String ownerId, Duration duration) {
        validateDuration(duration);
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "INSERT INTO foundgine_mutation_recovery_lease(request_id,owner_id,lease_epoch,expires_at) "
                + "VALUES(?,?,1,clock_timestamp() + (? * interval '1 millisecond')) "
                + "ON CONFLICT(request_id) DO UPDATE SET owner_id=EXCLUDED.owner_id, "
                + "lease_epoch=foundgine_mutation_recovery_lease.lease_epoch+1, "
                + "expires_at=clock_timestamp() + (? * interval '1 millisecond') "
                + "WHERE foundgine_mutation_recovery_lease.expires_at <= clock_timestamp() RETURNING lease_epoch,expires_at")) {
            p.setString(1, requestId); p.setString(2, ownerId); p.setLong(3, duration.toMillis()); p.setLong(4, duration.toMillis());
            try (ResultSet r = p.executeQuery()) { return r.next() ? Optional.of(new RecoveryLease(requestId, ownerId, r.getLong(1), r.getTimestamp(2).toInstant())) : Optional.empty(); }
        } catch (Exception e) { throw unavailable(e); }
    }

    @Override public Optional<RecoveryLease> tryRenewRecoveryLease(RecoveryLease lease, Duration duration) {
        validateDuration(duration);
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "UPDATE foundgine_mutation_recovery_lease SET expires_at=clock_timestamp() + (? * interval '1 millisecond') "
                + "WHERE request_id=? AND owner_id=? AND lease_epoch=? AND expires_at > clock_timestamp() RETURNING expires_at")) {
            p.setLong(1, duration.toMillis()); p.setString(2, lease.requestId()); p.setString(3, lease.ownerId()); p.setLong(4, lease.epoch());
            try (ResultSet r = p.executeQuery()) { return r.next() ? Optional.of(new RecoveryLease(lease.requestId(), lease.ownerId(), lease.epoch(), r.getTimestamp(1).toInstant())) : Optional.empty(); }
        } catch (Exception e) { throw unavailable(e); }
    }

    @Override public void releaseRecoveryLease(RecoveryLease lease) {
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "UPDATE foundgine_mutation_recovery_lease SET expires_at=clock_timestamp() WHERE request_id=? AND owner_id=? AND lease_epoch=?")) {
            p.setString(1, lease.requestId()); p.setString(2, lease.ownerId()); p.setLong(3, lease.epoch()); p.executeUpdate();
        } catch (Exception e) { throw unavailable(e); }
    }

    @Override public Optional<MutationExecutionRecord> tryUpdateWithRecoveryLease(long expectedVersion,
            MutationExecutionRecord updated, RecoveryLease lease) {
        Objects.requireNonNull(updated, "updated");
        if (!updated.requestId().equals(lease.requestId()))
            throw new IllegalArgumentException("The recovery lease must belong to the mutation request being updated.");
        MutationExecutionRecord stored = updated.withVersion(Math.addExact(expectedVersion, 1));
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "UPDATE foundgine_mutation_execution_ledger l SET request_id=?,record_version=?,state=?,started_at=?,audit_acknowledged=?,record_json=? "
                + "FROM foundgine_mutation_recovery_lease r WHERE l.identity_key=? AND l.record_version=? AND l.request_id=? "
                + "AND r.request_id=l.request_id AND r.owner_id=? AND r.lease_epoch=? AND r.expires_at > clock_timestamp()")) {
            p.setString(1, stored.requestId()); p.setLong(2, stored.version()); p.setString(3, stored.state().name());
            p.setTimestamp(4, Timestamp.from(stored.startedAt())); p.setBoolean(5, stored.auditAcknowledged());
            p.setString(6, MutationExecutionRecordJson.toJson(stored)); p.setString(7, hash(updated.identity()));
            p.setLong(8, expectedVersion); p.setString(9, lease.requestId()); p.setString(10, lease.ownerId()); p.setLong(11, lease.epoch());
            return p.executeUpdate() == 1 ? Optional.of(stored) : Optional.empty();
        } catch (Exception e) { throw unavailable(e); }
    }

    private static void validateDuration(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative() || duration.compareTo(Duration.ofHours(1)) > 0)
            throw new IllegalArgumentException("Recovery lease duration must be > 0 and <= 1 hour.");
    }

    @Override public CreateResult tryCreate(MutationExecutionRecord record) {
        Objects.requireNonNull(record, "record");
        MutationExecutionRecord stored = record.withVersion(1);
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "INSERT INTO foundgine_mutation_execution_ledger(identity_key,request_id,record_version,state,started_at,audit_acknowledged,record_json) "
                + "VALUES(?,?,1,?,?,?,?) ON CONFLICT(identity_key) DO NOTHING")) {
            bind(p, record, stored);
            if (p.executeUpdate() == 1) return new CreateResult(true, stored);
            return new CreateResult(false, findByIdentity(c, record.identity()).orElseThrow(
                    () -> new MutationLedgerException("The conflicting mutation ledger identity disappeared.")));
        } catch (MutationLedgerException e) { throw e; }
        catch (Exception e) { throw unavailable(e); }
    }

    @Override public Optional<MutationExecutionRecord> tryUpdate(long expectedVersion, MutationExecutionRecord updated) {
        Objects.requireNonNull(updated, "updated");
        MutationExecutionRecord stored = updated.withVersion(Math.addExact(expectedVersion, 1));
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "UPDATE foundgine_mutation_execution_ledger SET request_id=?,record_version=?,state=?,started_at=?,audit_acknowledged=?,record_json=? "
                + "WHERE identity_key=? AND record_version=?")) {
            p.setString(1, stored.requestId()); p.setLong(2, stored.version()); p.setString(3, stored.state().name());
            p.setTimestamp(4, Timestamp.from(stored.startedAt())); p.setBoolean(5, stored.auditAcknowledged());
            p.setString(6, MutationExecutionRecordJson.toJson(stored)); p.setString(7, hash(updated.identity()));
            p.setLong(8, expectedVersion);
            return p.executeUpdate() == 1 ? Optional.of(stored) : Optional.empty();
        } catch (Exception e) { throw unavailable(e); }
    }

    @Override public Optional<MutationExecutionRecord> find(String tenant, String subject, String idempotencyKey) {
        return find(tenant, subject, idempotencyKey, null, null);
    }

    @Override public Optional<MutationExecutionRecord> find(String tenant, String subject, String idempotencyKey,
            String semanticVersion, String contractFingerprint) {
        try (Connection c = dataSource.getConnection()) {
            return findByIdentity(c, MutationExecutionRecord.identity(
                    tenant, subject, idempotencyKey, semanticVersion, contractFingerprint));
        } catch (Exception e) { throw unavailable(e); }
    }

    @Override public Optional<MutationExecutionRecord> findByRequestId(String requestId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "SELECT record_json FROM foundgine_mutation_execution_ledger WHERE request_id=?")) {
            p.setString(1, requestId);
            try (ResultSet r = p.executeQuery()) { return r.next() ? Optional.of(MutationExecutionRecordJson.fromJson(r.getString(1))) : Optional.empty(); }
        } catch (Exception e) { throw unavailable(e); }
    }

    @Override public List<MutationExecutionRecord> listUnresolved(int limit) {
        if (limit <= 0) return List.of();
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(
                "SELECT record_json FROM foundgine_mutation_execution_ledger "
                + "WHERE state IN ('STARTED','IN_DOUBT') OR (state='COMMITTED' AND audit_acknowledged=FALSE) "
                + "ORDER BY started_at LIMIT ?")) {
            p.setInt(1, limit);
            List<MutationExecutionRecord> result = new ArrayList<>();
            try (ResultSet r = p.executeQuery()) { while (r.next()) result.add(MutationExecutionRecordJson.fromJson(r.getString(1))); }
            return List.copyOf(result);
        } catch (Exception e) { throw unavailable(e); }
    }

    private static Optional<MutationExecutionRecord> findByIdentity(Connection c, String identity) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT record_json FROM foundgine_mutation_execution_ledger WHERE identity_key=?")) {
            p.setString(1, hash(identity));
            try (ResultSet r = p.executeQuery()) { return r.next() ? Optional.of(MutationExecutionRecordJson.fromJson(r.getString(1))) : Optional.empty(); }
        }
    }

    private static void bind(PreparedStatement p, MutationExecutionRecord identity, MutationExecutionRecord stored) throws SQLException {
        p.setString(1, hash(identity.identity())); p.setString(2, stored.requestId()); p.setString(3, stored.state().name());
        p.setTimestamp(4, Timestamp.from(stored.startedAt())); p.setBoolean(5, stored.auditAcknowledged());
        p.setString(6, MutationExecutionRecordJson.toJson(stored));
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException("SHA-256 is unavailable.", e); }
    }
    private static MutationLedgerException unavailable(Exception e) {
        return new MutationLedgerException("The PostgreSQL mutation execution ledger is unavailable.", e);
    }
}
