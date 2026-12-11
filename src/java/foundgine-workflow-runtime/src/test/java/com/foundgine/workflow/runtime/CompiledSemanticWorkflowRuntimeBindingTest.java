package com.foundgine.workflow.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.ColumnId;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.SemanticModelBuilder;
import com.foundgine.core.semantic.metadata.ColumnMetadata;
import com.foundgine.core.semantic.metadata.ColumnReference;
import com.foundgine.core.semantic.metadata.EntityMetadata;
import com.foundgine.core.semantic.metadata.FieldMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.providers.storage.inmemory.InMemoryCompiler;
import com.foundgine.providers.storage.inmemory.InMemoryDataSet;
import com.foundgine.providers.storage.inmemory.InMemoryExecutionProvider;
import com.foundgine.providers.storage.inmemory.InMemoryRow;
import com.foundgine.runtime.FoundgineServiceCollectionExtensions;
import com.foundgine.runtime.FoundgineServiceRegistry;
import com.foundgine.runtime.IFoundgineExecutor;
import com.foundgine.workflow.CompiledSemanticWorkflow;
import com.foundgine.workflow.CompiledSemanticWorkflow.OperationCall;
import com.foundgine.workflow.CompiledSemanticWorkflow.Step;
import com.foundgine.workflow.StitchingException;
import com.foundgine.workflow.runtime.FoundgineSemanticWorkflowOperationExecutor.ExecutionScope;
import com.foundgine.workflow.runtime.FoundgineSemanticWorkflowOperationExecutor.IntegrationBinding;
import com.foundgine.workflow.runtime.FoundgineSemanticWorkflowOperationExecutor.SecurityContextResolver;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Compiled YAML workflow steps executed through the real Foundgine runtime (ReadIntent -> SemanticRequest ->
 * authorization -> planning -> provider), with the in-memory provider standing in for PostgreSQL.
 * Java parity for C# {@code CompiledSemanticWorkflowRuntimeBindingTests}.
 */
class CompiledSemanticWorkflowRuntimeBindingTest {
    private static final EntityId SUPPLIER = EntityId.create("Supplier");
    private static final EntityId PURCHASE_ORDER = EntityId.create("PurchaseOrder");
    private static final FieldId SUPPLIER_ID = FieldId.create("Supplier", "Id");
    private static final FieldId SUPPLIER_NAME = FieldId.create("Supplier", "Name");
    private static final FieldId SUPPLIER_COUNTRY = FieldId.create("Supplier", "Country");
    private static final FieldId ORDER_ID = FieldId.create("PurchaseOrder", "Id");
    private static final FieldId ORDER_SUPPLIER_ID = FieldId.create("PurchaseOrder", "SupplierId");
    private static final FieldId ORDER_EXPECTED = FieldId.create("PurchaseOrder", "ExpectedArrival");

    private static final String MAPPING = """
        {"entries":{"supplier-orders":{"description":"Supplier and its purchase orders.",
          "input":{"name":"supplier-orders-request","version":"1.0.0"},
          "requiredClaims":["supplychain.read"],
          "steps":[
            {"id":"supplier","operation":"read","model":"Foundgine.Samples.SupplyChain.Supplier@v1","integration":"supplier-v1-db",
             "adapter":"foundgine-postgresql","provider":"postgresql","capability":"query","select":["Country","Id","Name"],
             "joinFields":["Id"],"after":[],"requiredClaims":["supplychain.read"],"inputBindings":{"Name":"supplierName"}},
            {"id":"purchase-orders","operation":"read","model":"Foundgine.Samples.SupplyChain.PurchaseOrder@v1",
             "integration":"purchase-order-v1-db","adapter":"foundgine-postgresql","provider":"postgresql","capability":"query",
             "select":["ExpectedArrival","Id"],"joinFields":["Id","SupplierId"],"after":["supplier"],"requiredClaims":["supplychain.read"],
             "via":{"from":"supplier","relationship":"purchaseOrders","cardinality":"many","parentProperty":"Id","childProperty":"SupplierId"}}],
          "waves":[["supplier"],["purchase-orders"]]}}}
        """;

    private static final List<IntegrationBinding> BINDINGS = List.of(
            new IntegrationBinding("supplier-v1-db", "foundgine-postgresql", "postgresql"),
            new IntegrationBinding("purchase-order-v1-db", "foundgine-postgresql", "postgresql"));

    private static final CompiledSemanticWorkflow.EvidenceReference INPUT =
            new CompiledSemanticWorkflow.EvidenceReference("supplier-orders-request", "1.0.0");

    @Test
    void compiled_steps_execute_through_the_foundgine_runtime_and_provider() {
        var workflows = buildServices(new Security(false)).getRequiredService(FoundgineCompiledWorkflows.class);

        var result = workflows.execute("supplier-orders", "ref-1", INPUT, Map.of("supplierName", "Northwind Components"));

        // The input binding became a semantic equality filter: only the named supplier is read.
        var suppliers = result.steps().get("supplier");
        assertEquals(1, suppliers.size());
        var supplier = suppliers.get(0);
        assertEquals(7, supplier.get("Id"));
        assertEquals("Northwind Components", supplier.get("Name"));
        assertEquals("NZ", supplier.get("Country"));

        // Relationship keys became an IN filter on the child join field; rows carry the hidden join field and are keyed
        // by the names the compiled step declared, in identity order.
        var orders = result.steps().get("purchase-orders");
        assertEquals(List.of(41, 42), orders.stream().map(x -> x.get("Id")).toList());
        orders.forEach(row -> assertEquals(7, row.get("SupplierId")));
        assertEquals(List.of("ExpectedArrival", "Id", "SupplierId"), List.copyOf(new TreeSet<>(orders.get(0).keySet())));
    }

    @Test
    void child_step_is_skipped_when_the_parent_read_is_empty() {
        var security = new Security(false);
        var result = buildServices(security).getRequiredService(FoundgineCompiledWorkflows.class)
                .execute("supplier-orders", "ref-1", INPUT, Map.of("supplierName", "Nobody Ltd"));

        assertTrue(result.steps().get("supplier").isEmpty());
        assertTrue(result.steps().get("purchase-orders").isEmpty());
        assertEquals(List.of("supplier"), security.resolved);
    }

    @Test
    void unbound_integration_fails_closed_before_trust_is_resolved() {
        var security = new Security(false);
        var operations = new FoundgineSemanticWorkflowOperationExecutor(List.of(BINDINGS.get(0)), resolver(), security);
        var step = step("purchase-orders");

        assertThrows(StitchingException.class, () -> operations.execute(new OperationCall(
                "supplier-orders", step, Map.of(), Map.of(), List.of(7), "purchaseOrders", "ref-1")));
        assertTrue(security.resolved.isEmpty());
    }

    @Test
    void provider_mismatch_and_foreign_model_release_are_rejected() {
        var security = new Security(false);
        var supplier = step("supplier");
        Map<String, Object> input = Map.of("Name", "Northwind Components");

        var wrongProvider = new FoundgineSemanticWorkflowOperationExecutor(
                List.of(new IntegrationBinding("supplier-v1-db", "foundgine-postgresql", "sqlserver")), resolver(), security);
        assertThrows(StitchingException.class, () -> wrongProvider.execute(call(supplier, input)));

        var operations = new FoundgineSemanticWorkflowOperationExecutor(BINDINGS, resolver(), security);
        assertThrows(StitchingException.class, () -> operations.execute(
                call(withModel(supplier, "Foundgine.Samples.SupplyChain.Supplier@v2"), input)));
        assertTrue(security.resolved.isEmpty());
    }

    @Test
    void missing_or_unresolved_security_reference_is_denied() {
        var supplier = step("supplier");
        Map<String, Object> input = Map.of("Name", "Northwind Components");
        var operations = new FoundgineSemanticWorkflowOperationExecutor(BINDINGS, resolver(), new Security(true));

        assertThrows(SecurityException.class, () -> operations.execute(
                new OperationCall("supplier-orders", supplier, Map.of(), input, List.of(), null, null)));
        assertThrows(SecurityException.class, () -> operations.execute(call(supplier, input)));
    }

    @Test
    void unsupported_operation_kinds_are_not_guessed() {
        var supplier = step("supplier");
        var search = new Step(supplier.id(), "search", supplier.model(), supplier.integration(), supplier.adapter(),
                supplier.provider(), "search", supplier.select(), supplier.joinFields(), supplier.after(),
                supplier.requiredClaims(), supplier.inputBindings(), supplier.via());
        var operations = new FoundgineSemanticWorkflowOperationExecutor(BINDINGS, resolver(), new Security(false));
        assertThrows(StitchingException.class, () -> operations.execute(call(search, Map.of())));
    }

    @Test
    void unknown_selected_field_is_rejected_before_execution() {
        var security = new Security(false);
        var supplier = step("supplier");
        var unknown = new Step(supplier.id(), supplier.operation(), supplier.model(), supplier.integration(),
                supplier.adapter(), supplier.provider(), supplier.capability(), List.of("Id", "CreditLimit"),
                supplier.joinFields(), supplier.after(), supplier.requiredClaims(), supplier.inputBindings(), supplier.via());
        var operations = new FoundgineSemanticWorkflowOperationExecutor(BINDINGS, resolver(), security);
        assertThrows(StitchingException.class, () -> operations.execute(call(unknown, Map.of("Name", "x"))));
        assertTrue(security.resolved.isEmpty());
    }

    @Test
    void single_model_resolver_rejects_a_label_that_contradicts_the_model() {
        var fixture = fixture();
        var executor = engine(fixture);
        assertThrows(IllegalArgumentException.class,
                () -> FoundgineWorkflowEngineResolvers.singleModel(executor, fixture.model(), null));
        var resolver = FoundgineWorkflowEngineResolvers.singleModel(executor, fixture.model(), "v1");
        try (var lease = resolver.acquire("V1")) {
            assertSame(executor, lease.executor());
        }
        assertThrows(StitchingException.class, () -> resolver.acquire("v2"));
    }

    private static OperationCall call(Step step, Map<String, Object> filters) {
        return new OperationCall("supplier-orders", step, Map.of(), filters, List.of(), null, "ref-1");
    }

    private static Step withModel(Step s, String model) {
        return new Step(s.id(), s.operation(), model, s.integration(), s.adapter(), s.provider(), s.capability(), s.select(),
                s.joinFields(), s.after(), s.requiredClaims(), s.inputBindings(), s.via());
    }

    private static Step step(String id) {
        return catalog().get("supplier-orders").steps().stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
    }

    private static CompiledSemanticWorkflow.Catalog catalog() { return CompiledSemanticWorkflow.Catalog.fromJson(MAPPING); }

    private static FoundgineServiceRegistry buildServices(Security security) {
        var fixture = fixture();
        var services = new FoundgineServiceRegistry();
        FoundgineServiceCollectionExtensions.addFoundgine(services, fixture.model(),
                new InMemoryCompiler(fixture.metadata(), fixture.data()),
                new InMemoryExecutionProvider(fixture.metadata(), fixture.data()));
        services.addSingletonInstance(SecurityContextResolver.class, security);
        services.addSingletonInstance(CompiledSemanticWorkflow.Authorizer.class, (ref, workflow, step) -> { });
        FoundgineCompiledWorkflows.addFoundgineCompiledWorkflows(services, catalog(), BINDINGS, fixture.model(), "v1");
        return services;
    }

    private static FoundgineSemanticWorkflowOperationExecutor.EngineResolver resolver() {
        var fixture = fixture();
        return FoundgineWorkflowEngineResolvers.singleModel(engine(fixture), fixture.model(), "v1");
    }

    private static IFoundgineExecutor engine(Fixture fixture) {
        var services = new FoundgineServiceRegistry();
        FoundgineServiceCollectionExtensions.addFoundgine(services, fixture.model(),
                new InMemoryCompiler(fixture.metadata(), fixture.data()),
                new InMemoryExecutionProvider(fixture.metadata(), fixture.data()));
        return services.getRequiredService(IFoundgineExecutor.class);
    }

    private record Fixture(SemanticModel model, MetadataRegistry metadata, InMemoryDataSet data) {}

    private static Fixture fixture() {
        var model = new SemanticModelBuilder()
                .entity(SUPPLIER, "Supplier", e -> e
                        .identity(SUPPLIER_ID, "Id")
                        .field(SUPPLIER_NAME, "Name", String.class)
                        .field(SUPPLIER_COUNTRY, "Country", String.class))
                .entity(PURCHASE_ORDER, "PurchaseOrder", e -> e
                        .identity(ORDER_ID, "Id")
                        .field(ORDER_SUPPLIER_ID, "SupplierId", Integer.class)
                        .field(ORDER_EXPECTED, "ExpectedArrival", String.class))
                .build();

        var metadata = new MetadataRegistry();
        metadata.register(table(SUPPLIER, "Supplier", 10,
                new Column(SUPPLIER_ID, "Id", Integer.class), new Column(SUPPLIER_NAME, "Name", String.class),
                new Column(SUPPLIER_COUNTRY, "Country", String.class)));
        metadata.register(table(PURCHASE_ORDER, "PurchaseOrder", 20,
                new Column(ORDER_ID, "Id", Integer.class), new Column(ORDER_SUPPLIER_ID, "SupplierId", Integer.class),
                new Column(ORDER_EXPECTED, "ExpectedArrival", String.class)));

        var data = new InMemoryDataSet()
                .add(new InMemoryRow(SUPPLIER, Map.of(SUPPLIER_ID, 7, SUPPLIER_NAME, "Northwind Components", SUPPLIER_COUNTRY, "NZ")))
                .add(new InMemoryRow(SUPPLIER, Map.of(SUPPLIER_ID, 8, SUPPLIER_NAME, "Contoso Metals", SUPPLIER_COUNTRY, "AU")))
                .add(new InMemoryRow(PURCHASE_ORDER, Map.of(ORDER_ID, 42, ORDER_SUPPLIER_ID, 7, ORDER_EXPECTED, "2026-12-20")))
                .add(new InMemoryRow(PURCHASE_ORDER, Map.of(ORDER_ID, 41, ORDER_SUPPLIER_ID, 7, ORDER_EXPECTED, "2026-12-12")))
                .add(new InMemoryRow(PURCHASE_ORDER, Map.of(ORDER_ID, 43, ORDER_SUPPLIER_ID, 8, ORDER_EXPECTED, "2026-12-30")));
        return new Fixture(model, metadata, data);
    }

    private record Column(FieldId id, String name, Class<?> type) {}

    private static EntityMetadata table(EntityId entity, String name, int firstColumn, Column... fields) {
        var columns = new ArrayList<ColumnMetadata>();
        var fieldMetadata = new ArrayList<FieldMetadata>();
        for (int i = 0; i < fields.length; i++) {
            var column = new ColumnId(firstColumn + i);
            columns.add(new ColumnMetadata(column, fields[i].name()));
            fieldMetadata.add(new FieldMetadata(fields[i].id(), fields[i].name(), fields[i].type(), new ColumnReference(entity, column)));
        }
        return new EntityMetadata(entity, name, columns, null, fieldMetadata,
                new ColumnReference(entity, new ColumnId(firstColumn)), null, false, null, null);
    }

    private static final class Security implements SecurityContextResolver {
        private final boolean deny;
        final List<String> resolved = Collections.synchronizedList(new ArrayList<>());

        Security(boolean deny) { this.deny = deny; }

        @Override
        public ExecutionScope resolve(String securityContextReference, String workflow, Step step) {
            if (deny) return null;
            assertEquals("ref-1", securityContextReference);
            resolved.add(step.id());
            var values = new HashMap<String, Object>();
            values.put("tenant.id", 1);
            return new ExecutionScope(null, new ExecutionContext(values));
        }
    }
}
