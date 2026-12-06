package com.foundgine.providers.security.postgres;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.runtime.semantics.FoundgineModelLifecycleState;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class PostgresFoundgineVersionLifecycleCoordinatorTest {
    @Test void rejectsUnknownVersionBeforeDatabaseAccess() {
        var coordinator = new PostgresFoundgineVersionLifecycleCoordinator(new PGSimpleDataSource(), Set.of("v1"));
        assertThrows(IllegalArgumentException.class, () -> coordinator.getSnapshot("v2"));
    }

    @Test void coordinatesAdmissionRenewalAndRetirementAcrossInstances() {
        String url=System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url!=null&&!url.isBlank(),"Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL lifecycle integration tests.");
        var ds=new PGSimpleDataSource(); ds.setURL(url);
        String version="lifecycle-"+java.util.UUID.randomUUID();
        PostgresFoundgineVersionLifecycleMigrator.apply(ds);
        var a=new PostgresFoundgineVersionLifecycleCoordinator(ds,Set.of(version));
        var b=new PostgresFoundgineVersionLifecycleCoordinator(ds,Set.of(version));
        long leaseEpoch=a.acquireLease(version,"replica-a",Duration.ofSeconds(20));
        assertEquals(1,b.getSnapshot(version).activeLeaseCount());
        long retirementEpoch=b.beginRetirement(version);
        assertTrue(retirementEpoch>leaseEpoch);
        assertThrows(IllegalStateException.class,()->a.acquireLease(version,"replica-b",Duration.ofSeconds(20)));
        assertTrue(a.renewLease(version,"replica-a",leaseEpoch,Duration.ofSeconds(20)));
        assertThrows(IllegalStateException.class,()->b.completeRetirement(version,retirementEpoch));
        a.releaseLease(version,"replica-a",leaseEpoch);
        b.completeRetirement(version,retirementEpoch);
        assertEquals(FoundgineModelLifecycleState.RETIRED,a.getSnapshot(version).state());
    }
}
