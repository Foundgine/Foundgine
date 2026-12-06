package com.foundgine.providers.security.postgres;

import com.foundgine.runtime.semantics.FoundgineModelLifecycleState;
import com.foundgine.runtime.semantics.FoundgineVersionLifecycleSnapshot;
import com.foundgine.runtime.semantics.IFoundgineVersionLifecycleCoordinator;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/**
 * PostgreSQL-primary-backed distributed version lifecycle coordinator.
 * Each operation serializes on the version row; lease expiry is evaluated by PostgreSQL.
 * The DataSource must route to the writable primary. Database failures fail closed.
 */
public final class PostgresFoundgineVersionLifecycleCoordinator implements IFoundgineVersionLifecycleCoordinator {
    private static final String VERSIONS = "foundgine_version_lifecycle";
    private static final String LEASES = "foundgine_version_lifecycle_lease";
    private final DataSource dataSource;
    private final Set<String> versions;

    public PostgresFoundgineVersionLifecycleCoordinator(DataSource dataSource, Set<String> versions) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        if (versions == null || versions.stream().noneMatch(v -> v != null && !v.isBlank()))
            throw new IllegalArgumentException("At least one version is required.");
        this.versions = versions.stream().filter(v -> v != null && !v.isBlank())
                .map(v -> v.toUpperCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    @Override public FoundgineVersionLifecycleSnapshot getSnapshot(String version) {
        String v = requireVersion(version);
        return transaction(c -> {
            ensureVersion(c, v);
            try (PreparedStatement p = c.prepareStatement("SELECT state, fencing_epoch FROM " + VERSIONS + " WHERE version_key=? FOR UPDATE")) {
                p.setString(1, v);
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next()) throw new SQLException("Lifecycle row disappeared.");
                    String state = r.getString(1); long epoch = r.getLong(2);
                    r.close();
                    int count = countActive(c, v);
                    return new FoundgineVersionLifecycleSnapshot(parseState(state), epoch, count);
                }
            }
        });
    }

    @Override public long acquireLease(String version, String leaseId, Duration duration) {
        String v = requireVersion(version); validateLease(leaseId, duration); long millis = duration.toMillis();
        return transaction(c -> {
            ensureVersion(c, v);
            String state; long epoch;
            try (PreparedStatement p = c.prepareStatement("SELECT state, fencing_epoch FROM " + VERSIONS + " WHERE version_key=? FOR UPDATE")) {
                p.setString(1, v); try (ResultSet r = p.executeQuery()) { if (!r.next()) throw new SQLException("Missing lifecycle row."); state=r.getString(1); epoch=r.getLong(2); }
            }
            if (!"ACTIVE".equals(state)) throw new IllegalStateException("Version is " + state + " and cannot admit executions.");
            try (PreparedStatement cleanup = c.prepareStatement("DELETE FROM " + LEASES + " WHERE version_key=? AND expires_at<=clock_timestamp()")) { cleanup.setString(1, v); cleanup.executeUpdate(); }
            try (PreparedStatement p = c.prepareStatement("INSERT INTO " + LEASES + " (version_key, lease_id, fencing_epoch, expires_at) VALUES (?, ?, ?, clock_timestamp() + (? * INTERVAL '1 millisecond'))")) {
                p.setString(1,v); p.setString(2,leaseId); p.setLong(3,epoch); p.setLong(4,millis); p.executeUpdate();
            }
            return epoch;
        });
    }

    @Override public boolean renewLease(String version, String leaseId, long fencingEpoch, Duration duration) {
        String v=requireVersion(version); validateLease(leaseId,duration); long millis=duration.toMillis();
        return transaction(c -> {
            ensureVersion(c,v);
            try (PreparedStatement lock=c.prepareStatement("SELECT state FROM " + VERSIONS + " WHERE version_key=? FOR UPDATE")) { lock.setString(1,v); try(ResultSet r=lock.executeQuery()){ if(!r.next()) throw new SQLException("Missing lifecycle row."); if("RETIRED".equals(r.getString(1))) return false; } }
            try (PreparedStatement p=c.prepareStatement("UPDATE " + LEASES + " SET expires_at=clock_timestamp() + (? * INTERVAL '1 millisecond') WHERE version_key=? AND lease_id=? AND fencing_epoch=? AND expires_at>clock_timestamp()")) {
                p.setLong(1,millis); p.setString(2,v); p.setString(3,leaseId); p.setLong(4,fencingEpoch); return p.executeUpdate()==1;
            }
        });
    }

    @Override public void releaseLease(String version, String leaseId, long fencingEpoch) {
        String v=requireVersion(version); if(leaseId==null || leaseId.isBlank()) throw new IllegalArgumentException("Lease identifier is required.");
        transaction(c -> {
            ensureVersion(c,v);
            try (PreparedStatement lock=c.prepareStatement("SELECT version_key FROM " + VERSIONS + " WHERE version_key=? FOR UPDATE")) { lock.setString(1,v); try(ResultSet r=lock.executeQuery()){ if(!r.next()) throw new SQLException("Missing lifecycle row."); } }
            try(PreparedStatement p=c.prepareStatement("DELETE FROM " + LEASES + " WHERE version_key=? AND lease_id=? AND fencing_epoch=?")){p.setString(1,v);p.setString(2,leaseId);p.setLong(3,fencingEpoch);p.executeUpdate();}
            return null;
        });
    }

    @Override public long beginRetirement(String version) {
        String v=requireVersion(version);
        return transaction(c -> {
            ensureVersion(c,v);
            try(PreparedStatement p=c.prepareStatement("UPDATE " + VERSIONS + " SET state='RETIRING', fencing_epoch=fencing_epoch+1 WHERE version_key=? AND state='ACTIVE' RETURNING fencing_epoch")) {
                p.setString(1,v); try(ResultSet r=p.executeQuery()){ if(r.next()) return r.getLong(1); }
            }
            try(PreparedStatement p=c.prepareStatement("SELECT state,fencing_epoch FROM " + VERSIONS + " WHERE version_key=?")){p.setString(1,v);try(ResultSet r=p.executeQuery()){if(!r.next())throw new SQLException("Missing lifecycle row.");if("RETIRED".equals(r.getString(1))) throw new IllegalStateException("Version is already retired.");return r.getLong(2);}}
        });
    }

    @Override public void completeRetirement(String version, long fencingEpoch) {
        String v=requireVersion(version);
        transaction(c -> {
            ensureVersion(c,v);
            String state; long epoch;
            try(PreparedStatement p=c.prepareStatement("SELECT state,fencing_epoch FROM " + VERSIONS + " WHERE version_key=? FOR UPDATE")){p.setString(1,v);try(ResultSet r=p.executeQuery()){if(!r.next())throw new SQLException("Missing lifecycle row.");state=r.getString(1);epoch=r.getLong(2);}}
            if("RETIRED".equals(state)) return null;
            if(!"RETIRING".equals(state)||epoch!=fencingEpoch) throw new IllegalStateException("Lifecycle state or fencing epoch changed during retirement.");
            try(PreparedStatement p=c.prepareStatement("DELETE FROM " + LEASES + " WHERE version_key=? AND expires_at<=clock_timestamp()")){p.setString(1,v);p.executeUpdate();}
            if(countActive(c,v)!=0) throw new IllegalStateException("Version still has active distributed leases.");
            try(PreparedStatement p=c.prepareStatement("UPDATE " + VERSIONS + " SET state='RETIRED' WHERE version_key=? AND state='RETIRING' AND fencing_epoch=?")){p.setString(1,v);p.setLong(2,fencingEpoch);if(p.executeUpdate()!=1)throw new SQLException("Retirement compare-and-set failed.");}
            return null;
        });
    }

    private static void ensureVersion(Connection c,String v)throws SQLException {
        try(PreparedStatement p=c.prepareStatement("INSERT INTO " + VERSIONS + " (version_key,state,fencing_epoch) VALUES (?,'ACTIVE',1) ON CONFLICT (version_key) DO NOTHING")){p.setString(1,v);p.executeUpdate();}
    }
    private static int countActive(Connection c,String v)throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT count(*) FROM " + LEASES + " WHERE version_key=? AND expires_at>clock_timestamp()")){p.setString(1,v);try(ResultSet r=p.executeQuery()){if(!r.next())throw new SQLException("Lease count unavailable.");return r.getInt(1);}}
    }
    private String requireVersion(String version){if(version==null||version.isBlank()||!versions.contains(version.toUpperCase(Locale.ROOT)))throw new IllegalArgumentException("Unknown version '"+version+"'.");return version.toUpperCase(Locale.ROOT);}
    private static void validateLease(String id,Duration d){if(id==null||id.isBlank())throw new IllegalArgumentException("Lease identifier is required.");if(d==null||d.isZero()||d.isNegative())throw new IllegalArgumentException("Lease duration must be positive.");try{if(d.toMillis()<1)throw new IllegalArgumentException("Lease duration must be at least one millisecond.");}catch(ArithmeticException e){throw new IllegalArgumentException("Lease duration is too large.",e);}}
    private static FoundgineModelLifecycleState parseState(String s){return switch(s){case "ACTIVE"->FoundgineModelLifecycleState.ACTIVE;case "RETIRING"->FoundgineModelLifecycleState.RETIRING;case "RETIRED"->FoundgineModelLifecycleState.RETIRED;default->throw new IllegalStateException("Unknown PostgreSQL lifecycle state: "+s);};}
    @FunctionalInterface private interface SqlWork<T>{T run(Connection c)throws Exception;}
    private <T>T transaction(SqlWork<T> work){try(Connection c=dataSource.getConnection()){boolean auto=c.getAutoCommit();c.setAutoCommit(false);try{T value=work.run(c);c.commit();return value;}catch(Exception e){c.rollback();if(e instanceof RuntimeException re)throw re;throw new IllegalStateException("PostgreSQL version lifecycle operation failed; failing closed.",e);}finally{c.setAutoCommit(auto);}}catch(SQLException e){throw new IllegalStateException("PostgreSQL version lifecycle coordinator unavailable; failing closed.",e);}}
}
