package com.foundgine.providers.storage.inmemory;

import static com.foundgine.core.execution.AccessConformance.*;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.mutation.ExecutionMutationIR;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Runs src/conformance/access-kit-scenarios.json against the in-memory inspector and a test-only document adapter.
 * Both are checked against the same authority.
 */
class AccessKitTest {
    private static final Metadata MODEL = new Metadata();
    private static final ExecutionContext CONTEXT = new ExecutionContext(Map.of("context.TenantId", 7));
    private static final SemanticPlanAuthorizationBinding AUTHORITY =
            new SemanticPlanAuthorizationBinding("test-contract", "test-authorization");
    private static final AuthorizationPredicate TENANT = same("TenantId", "TenantId");

    @Test
    void documentArtifactsGetTheSharedVerdicts() throws Exception {
        var kit = kit();
        for (var section : List.of("documentRead", "documentWrite")) {
            assertFalse(kit.get(section).isEmpty());
            for (JsonNode item : kit.get(section)) {
                var name = section + ": " + item.get("name").asText();
                var gate = gate(new DocumentAccessInspector(), documentBinding());
                var artifact = new DocumentAccessInspector.DocumentArtifact(item.get("artifact").toString());
                verdict(name, item.get("expected").asText(), () -> {
                    if (section.equals("documentRead"))
                        gate.approve("test", ExecutionManifest.from(read(null)), artifact, CONTEXT);
                    else gate.approveWrite("test", manifest(write(null)), artifact, CONTEXT);
                });
            }
        }
    }

    @Test
    void inMemoryArtifactsGetTheSharedVerdicts() throws Exception {
        var memory = kit().get("memory");
        assertFalse(memory.isEmpty());
        for (JsonNode item : memory) {
            var name = item.get("name").asText();
            var isRead = item.get("operation").asText().equals("read");
            var gate = gate(new InMemoryAccessInspector(MODEL),
                    memoryBinding(name.equals("optional relationship")));
            // These are part of the authority itself: the engine cannot carry it out, so nothing may be approved.
            var authority = Set.of("filter on a child", "relationship filter", "upsert with a filter",
                    "new-value rule the engine would skip").contains(name) ? name : null;
            var artifact = authority != null ? authority
                    : name.equals("faithful") || name.equals("optional relationship") ? null : name;
            verdict(item.get("operation").asText() + ": " + name, item.get("expected").asText(), () -> {
                if (isRead)
                    gate.approve("test", ExecutionManifest.from(read(authority)), new InMemoryPlan(read(artifact)),
                            CONTEXT);
                else gate.approveWrite("test", manifest(write(authority)), write(artifact), CONTEXT);
            });
        }
    }

    @Test
    void anApprovedReadReturnsOnlyAuthorizedRows() {
        var gate = gate(new InMemoryAccessInspector(MODEL), memoryBinding(false));
        var ir = read(null);
        var compiler = new InMemoryCompiler(MODEL, data());
        var plan = compiler.compile(ir);
        var approval = gate.approve("test", ExecutionManifest.from(ir), plan, CONTEXT);

        var checkedContext = gate.ensureApproved(approval, ExecutionManifest.from(ir), plan, CONTEXT);
        var result = compiler.executeAsyncResult(plan, checkedContext, CancellationToken.NONE);

        assertEquals(1, result.rows().size());
        var cells = result.rows().get(0).effectiveCells();
        assertEquals(1, cells.get(new ExecutionCellKey(1, new EntityId(1), new FieldId(11))));
        assertEquals(5, cells.get(new ExecutionCellKey(2, new EntityId(2), new FieldId(21))));
    }

    @Test
    void anApprovedWriteLeavesOtherTenantsAlone() {
        var gate = gate(new InMemoryAccessInspector(MODEL), memoryBinding(false));
        var ir = write(null);
        var approval = gate.approveWrite("test", manifest(ir), ir, CONTEXT);
        var data = data();

        var checkedContext = gate.ensureApproved(approval, manifest(ir), ir, CONTEXT);
        new InMemoryMutationExecutionProvider(MODEL, data).executeBatch(ir, checkedContext);

        assertEquals(List.of(10, 0),
                data.get(new EntityId(1)).stream().map(x -> x.values().get(new FieldId(14))).toList());
    }

    @Test
    void aChangedArtifactLosesItsApproval() {
        var gate = gate(new InMemoryAccessInspector(MODEL), memoryBinding(false));
        var ir = write(null);
        var approval = gate.approveWrite("test", manifest(ir), ir, CONTEXT);

        verdict("changed", "access.approval.mismatch",
                () -> gate.ensureApproved(approval, manifest(ir), write("value changed")));
    }

    private static void verdict(String name, String expected, Runnable action) {
        if (expected.equals("approved")) assertDoesNotThrow(action::run, name);
        else assertEquals(expected, assertThrows(RejectedException.class, action::run, name).code(), name);
    }

    private static JsonNode kit() throws Exception {
        return new ObjectMapper().readTree(Files.readString(Path.of("../../conformance/access-kit-scenarios.json")));
    }

    private static Gate gate(ArtifactInspector inspector, StorageBinding binding) {
        var capabilities = new EnumMap<Guarantee, Level>(Guarantee.class);
        for (var g : Guarantee.values()) capabilities.put(g, Level.VERIFIED);
        return new Gate(List.of(new Registration("test", inspector, capabilities, binding, Set.of())));
    }

    private static StorageColumn column(long field, String member, String column) {
        return new StorageColumn(new FieldId(field), member, column);
    }

    private static StorageBinding documentBinding() {
        return new StorageBinding(
                List.of(
                        new StorageEntity(new EntityId(1), "customer", List.of(
                                column(11, "Id", "_id"), column(12, "TenantId", "tenantId"),
                                column(13, "Status", "status"), column(14, "Amount", "amount"))),
                        new StorageEntity(new EntityId(2), "order", List.of(
                                column(21, "Id", "_id"), column(22, "TenantId", "tenantId"),
                                column(23, "CustomerId", "customerId")))),
                List.of(new StorageRelationship(new RelationshipId(7), "_id", "customerId", true)));
    }

    private static StorageBinding memoryBinding(boolean optional) {
        var entities = new ArrayList<StorageEntity>();
        for (long id : new long[] {1, 2}) {
            var entity = MODEL.getEntity(new EntityId(id));
            entities.add(new StorageEntity(entity.entityId(), InMemoryAccessInspector.objectName(entity.entityId()),
                    entity.effectiveFields().stream().map(f -> new StorageColumn(
                            f.id(), f.name(), InMemoryAccessInspector.columnName(f.id()))).toList()));
        }
        return new StorageBinding(entities, List.of(new StorageRelationship(new RelationshipId(7),
                InMemoryAccessInspector.columnName(new FieldId(11)),
                InMemoryAccessInspector.columnName(new FieldId(23)), optional)));
    }

    private static AuthorizationPredicate same(String member, String context) {
        return AuthorizationPredicate.equal(
                AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("row"), member),
                AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("context"), context));
    }

    private static SemanticFieldFilter eq(long field, Object value) {
        return new SemanticFieldFilter(new FieldId(field), SemanticFilterOperator.EQ, value);
    }

    private static ExecutionIR read(String variant) {
        SemanticFilterExpression filter = eq(13, "open");
        if ("relationship filter".equals(variant))
            filter = new SemanticRelationshipFilter(
                    new RelationshipId(7), SemanticRelationshipQuantifier.SOME, eq(21, 5));
        var child = new ExecutionIRNode(2, ExecutionOperation.TRAVERSE, new EntityId(2),
                List.of(new FieldId(21)), new RelationshipId(7), null, List.of(),
                "filter on a child".equals(variant)
                        ? new SemanticQueryOptions(eq(21, 5), null, null, null, null) : null,
                "child row rule removed".equals(variant) ? null : TENANT, null);
        var related = "relationship filter".equals(variant)
                ? List.of(new RelatedRowAuthorization(new RelationshipId(7), TENANT)) : null;
        var options = "filter removed".equals(variant) ? null
                : new SemanticQueryOptions(filter, null, null, null, null, related);
        var fields = "extra field returned".equals(variant)
                ? List.of(new FieldId(11), new FieldId(12)) : List.of(new FieldId(11));
        var root = new ExecutionIRNode(1, ExecutionOperation.SCAN, new EntityId(1), fields, null, null,
                List.of(child), options, "row rule removed".equals(variant) ? null : TENANT, null);
        return new ExecutionIR(root, List.of(), AUTHORITY);
    }

    private static MutationEntitySchema schema(long id, String name, long... fields) {
        var columns = new HashSet<ColumnId>();
        var mapped = new HashMap<FieldId, ColumnId>();
        for (var field : fields) {
            columns.add(new ColumnId(field + 100));
            mapped.put(new FieldId(field), new ColumnId(field + 100));
        }
        return new MutationEntitySchema(new EntityId(id), name, columns, mapped, new ColumnId(fields[0] + 100));
    }

    private static MutationFieldValue set(long field, Object value) {
        return new MutationFieldValue(new ColumnId(field + 100), value);
    }

    private static ExecutionMutationIR write(String variant) {
        var customer = schema(1, "Customer", 11, 12, 13, 14);
        var order = schema(2, "Order", 21, 22, 23);
        SemanticFilterExpression open = "relationship filter".equals(variant)
                ? new SemanticRelationshipFilter(
                        new RelationshipId(7), SemanticRelationshipQuantifier.SOME, eq(21, 5))
                : eq(13, "open");
        var newValues = "new-value rule the engine would skip".equals(variant) ? same("Status", "Status") : TENANT;
        var operations = new ArrayList<>(List.of(
                new MutationOperation(customer, MutationKind.UPDATE,
                        List.of(set(14, "value changed".equals(variant) ? 11 : 10)), open, null,
                        List.of(new FieldId(11)),
                        new MutationRowRules("update row rule removed".equals(variant) ? null : TENANT, List.of(),
                                newValues)),
                new MutationOperation(order, MutationKind.CREATE,
                        List.of(MutationFieldValue.fromPrevious(new ColumnId(123), 0, new FieldId(11)), set(22, 7)),
                        null, null, null, new MutationRowRules(null, List.of(), TENANT)),
                new MutationOperation(order, MutationKind.DELETE, List.of(), eq(21, 5), null, null,
                        new MutationRowRules(
                                "delete row rule removed".equals(variant) ? null : TENANT, List.of(), null)),
                new MutationOperation(customer, MutationKind.UPSERT, List.of(set(11, 1), set(12, 7), set(13, "open")),
                        "upsert with a filter".equals(variant) ? eq(13, "open") : null,
                        List.of(new ColumnId(111)), null, new MutationRowRules(TENANT, List.of(), TENANT))));
        if ("extra operation".equals(variant)) operations.add(operations.get(2));
        return new ExecutionMutationIR(operations,
                List.of(new MutationDependency(0, 1, new FieldId(11), new ColumnId(123))), List.of());
    }

    private static MutationConformance.Manifest manifest(ExecutionMutationIR ir) {
        return MutationConformance.Manifest.from(ir, AUTHORITY);
    }

    private static InMemoryRow row(long entity, Object... pairs) {
        var values = new LinkedHashMap<FieldId, Object>();
        for (int i = 0; i < pairs.length; i += 2)
            values.put(new FieldId((Integer) pairs[i]), pairs[i + 1]);
        return new InMemoryRow(new EntityId(entity), values);
    }

    private static InMemoryDataSet data() {
        return new InMemoryDataSet()
                .add(row(1, 11, 1, 12, 7, 13, "open", 14, 0))
                .add(row(1, 11, 2, 12, 8, 13, "open", 14, 0))
                .add(row(2, 21, 5, 22, 7, 23, 1))
                .add(row(2, 21, 6, 22, 8, 23, 1));
    }

    private static final class Metadata implements IMetadataProvider {
        private final EntityMetadata customer = entity(1, "Customer",
                field(1, 11, "Id", int.class), field(1, 12, "TenantId", int.class),
                field(1, 13, "Status", String.class), field(1, 14, "Amount", int.class));
        private final EntityMetadata order = entity(2, "Order",
                field(2, 21, "Id", int.class), field(2, 22, "TenantId", int.class),
                field(2, 23, "CustomerId", int.class));

        private static FieldMetadata field(long entity, long id, String name, Class<?> type) {
            return new FieldMetadata(new FieldId(id), name, type,
                    new ColumnReference(new EntityId(entity), new ColumnId(id + 100)));
        }

        private static EntityMetadata entity(long id, String name, FieldMetadata... fields) {
            return new EntityMetadata(new EntityId(id), name, List.of(), null, List.of(fields),
                    fields[0].column(), null, false, null, null, null);
        }

        public EntityMetadata getEntity(EntityId id) {
            return id.value() == 1 ? customer : order;
        }

        public RelationshipMetadata getRelationship(RelationshipId id) {
            return new RelationshipMetadata(id, new EntityId(1), new EntityId(2), "Orders",
                    new ColumnReference(new EntityId(1), new ColumnId(111)),
                    new ColumnReference(new EntityId(2), new ColumnId(123)), true, null);
        }

        public ModelMetadata getModel(ModelId id) {
            throw new UnsupportedOperationException();
        }

        public ConnectionMetadata getConnection(ConnectionId id) {
            throw new UnsupportedOperationException();
        }

        public ConversionMetadata findConversion(Class<?> source, Class<?> target) {
            return null;
        }

        public AuthorizationMetadata getAuthorization(AuthorizationId id) {
            throw new UnsupportedOperationException();
        }
    }
}
