package com.enterprise.erp.foundgine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.enterprise.erp.integration.ErpIntentReader;
import com.enterprise.erp.integration.ErpIntentSpec;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The open-intent read path against Hibernate and H2: tenant scope comes from the activity's tenant, never from the intent. */
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ErpOpenIntentReadJpaTest {
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private JdbcTemplate jdbc;
    private ErpIntentReader reader;

    @BeforeEach
    void setUp() {
        reader = new ErpIntentReader(entityManagerFactory);
        jdbc.update("delete from erp_customers");
        insertCustomer("CUS-A", "tenant-a", 101, "Tenant A customer");
        insertCustomer("CUS-B", "tenant-b", 202, "Tenant B customer");
    }

    @Test
    void readsOnlyTheActivityTenantsRows() {
        var rows = reader.read("tenant-a", Map.of("read", "Customer", "select", List.of("Name")));
        assertEquals(1, rows.size());
        // Row key naming is the provider's; assert on the value so this does not depend on it.
        assertTrue(rows.get(0).containsValue("Tenant A customer"), rows.toString());
    }

    @Test
    void anIntentFilterCannotWidenTheTenantScope() {
        var rows = reader.read("tenant-a", Map.of("read", "Customer", "select", List.of("Name"),
                "where", Map.of("TenantId", "tenant-b")));
        assertEquals(0, rows.size());
    }

    @Test
    void anIntentCannotSmuggleItsOwnTenant() {
        assertThrows(ErpIntentSpec.IntentRejectedException.class, () -> reader.read("tenant-a",
                Map.of("read", "Customer", "select", List.of("Name"), "tenantId", "tenant-b")));
    }

    @Test
    void aMissingTenantIsRejected() {
        assertThrows(ErpIntentSpec.IntentRejectedException.class,
                () -> reader.read(" ", Map.of("read", "Customer", "select", List.of("Name"))));
    }

    @Test
    void internalFieldsAreNotReadableByTheOrchestrator() {
        assertThrows(RuntimeException.class,
                () -> reader.read("tenant-a", Map.of("read", "SalesOrder", "select", List.of("CorrelationId"))));
    }

    @Test
    void anUnknownEntityIsRefused() {
        assertThrows(RuntimeException.class,
                () -> reader.read("tenant-a", Map.of("read", "NoSuchEntity", "select", List.of("Name"))));
    }

    private void insertCustomer(String id, String tenant, int crmId, String name) {
        jdbc.update("""
                insert into erp_customers
                    (erp_customer_id, tenant_id, crm_customer_id, kind, name, email, phone, status)
                values (?, ?, ?, 'Business', ?, '', '', 'Active')
                """, id, tenant, crmId, name);
    }
}
