package com.foundgine.providers.storage.sql;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.AccessConformance.*;
import com.foundgine.core.execution.MutationConformance.*;
import com.foundgine.core.execution.mutation.ExecutionMutationIR;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Runs the write cases shared with C# (src/conformance/access-write-vectors.json). */
class AccessWriteConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theGateReachesTheSharedWriteVerdicts() throws Exception {
        var vectors = vectors();
        assertFalse(vectors.get("cases").isEmpty());
        for (JsonNode item : vectors.get("cases")) {
            String name = item.get("name").asText();
            String expected = item.get("expected").asText();
            var gate = gate(vectors, item);
            var artifact = new Artifact(item.get("description").toString());
            var manifest = manifest(item.has("batch") ? item.get("batch").asText() : null, "test-authorization");

            if (!expected.equals("approved")) {
                var refused = assertThrows(RejectedException.class,
                        () -> gate.approveWrite("test", manifest, artifact, tenant(7)), name);
                assertEquals(expected, refused.code(), name);
                continue;
            }
            var approval = assertDoesNotThrow(
                    () -> gate.approveWrite("test", manifest, artifact, tenant(7)), name);
            gate.ensureApproved(approval, manifest, artifact, tenant(7));
            code("access.context.mismatch",
                    () -> gate.ensureApproved(approval, manifest, artifact, tenant(8)));
            code("access.context.mismatch", () -> gate.ensureApproved(approval, manifest, artifact));
            code("access.context.missing", () -> gate.approveWrite("test", manifest, artifact));
        }
    }

    private static com.foundgine.core.execution.ExecutionContext tenant(int id) {
        return new com.foundgine.core.execution.ExecutionContext(java.util.Map.of("context.TenantId", id));
    }

    @Test
    void theManifestHasTheSameFingerprintInBothLanguages() throws Exception {
        assertEquals(vectors().get("manifestFingerprint").asText(),
                manifest(null, "test-authorization").fingerprint());
    }

    @Test
    void aWriteApprovalCoversOneGateArtifactAndAuthority() throws Exception {
        var vectors = vectors();
        var item = vectors.get("cases").get(0);
        var gate = gate(vectors, item);
        var artifact = new Artifact(item.get("description").toString());
        var manifest = manifest(null, "test-authorization");
        var approval = gate.approveWrite("test", manifest, artifact, tenant(7));

        code("access.approval.foreign", () -> gate(vectors, item).ensureApproved(approval, manifest, artifact));
        code("access.approval.mismatch",
                () -> gate.ensureApproved(approval, manifest(null, "other"), artifact));
        artifact.text += " ";
        code("access.approval.mismatch", () -> gate.ensureApproved(approval, manifest, artifact));
        code("access.unprovable",
                () -> gate.approveWrite("test", manifest, new Artifact("not a description")));
    }

    @Test
    void aManifestNeedsRowRulesAndConsistentDependencies() {
        var binding = new SemanticPlanAuthorizationBinding("test-contract", "test-authorization");
        var ir = ir(null);
        var unauthorized = ir.operations().stream().map(x -> new MutationOperation(
                x.entity(), x.kind(), x.fields(), x.filter(), x.conflictColumns(), x.returnFields(), null)).toList();
        assertThrows(IllegalStateException.class, () -> MutationConformance.Manifest.from(
                new ExecutionMutationIR(unauthorized, ir.dependencies(), List.of()), binding));
        assertThrows(IllegalStateException.class, () -> MutationConformance.Manifest.from(
                new ExecutionMutationIR(ir.operations(), List.of(), List.of()), binding));
    }

    private static void code(String expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(RejectedException.class, action).code());
    }

    private static JsonNode vectors() throws Exception {
        return JSON.readTree(Files.readString(Path.of("../../conformance/access-write-vectors.json")));
    }

    private static final class Artifact {
        private String text;

        private Artifact(String text) {
            this.text = text;
        }
    }

    private static final class Inspector implements WriteInspector {
        public String dialect() {
            return "test";
        }

        public ArtifactDigest digest(Object artifact) {
            return new ArtifactDigest(((Artifact) artifact).text, "");
        }

        public AccessConformance.Inspection inspect(Object artifact) {
            return AccessConformance.Inspection.unprovable("write-only");
        }

        public MutationConformance.Inspection inspectWrite(Object artifact) {
            try {
                return new MutationConformance.Inspection(
                        description(JSON.readTree(((Artifact) artifact).text)), null);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }

    private static Gate gate(JsonNode vectors, JsonNode item) {
        var capabilities = new EnumMap<Guarantee, Level>(Guarantee.class);
        for (var g : Guarantee.values()) capabilities.put(g, Level.VERIFIED);
        if (item.has("capabilities"))
            item.get("capabilities").fields().forEachRemaining(change -> capabilities.put(
                    Guarantee.valueOf(change.getKey().toUpperCase(Locale.ROOT)),
                    Level.valueOf(change.getValue().asText().toUpperCase(Locale.ROOT))));
        var accepted = new HashSet<Guarantee>();
        if (item.has("accept"))
            item.get("accept").forEach(x -> accepted.add(Guarantee.valueOf(x.asText().toUpperCase(Locale.ROOT))));
        return new Gate(List.of(
                new Registration("test", new Inspector(), capabilities, binding(vectors), accepted)));
    }

    private static StorageBinding binding(JsonNode vectors) {
        var entities = new ArrayList<StorageEntity>();
        for (var e : vectors.get("binding").get("entities")) {
            var columns = new ArrayList<StorageColumn>();
            for (var c : e.get("columns"))
                columns.add(new StorageColumn(
                        new FieldId(c.get(0).asLong()), c.get(1).asText(), c.get(2).asText()));
            entities.add(new StorageEntity(
                    new EntityId(e.get("entity").asLong()), e.get("object").asText(), columns));
        }
        return new StorageBinding(entities, List.of());
    }

    // Field ids match the binding; the planner's own column ids are the field id plus 100.
    private static MutationEntitySchema entity(long id, String name, long... fields) {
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

    private static ExecutionMutationIR ir(String batch) {
        var customer = entity(1, "Customer", 11, 12, 13, 14);
        var order = entity(2, "Order", 21, 22, 23);
        var tenant = AuthorizationPredicate.equal(
                AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("row"), "TenantId"),
                AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("context"), "TenantId"));
        var open = new SemanticFieldFilter(new FieldId(13), SemanticFilterOperator.EQ, "open");
        var five = new SemanticFieldFilter(new FieldId(21), SemanticFilterOperator.EQ, 5);
        var relatedRules = "related rule".equals(batch)
                ? List.of(new RelatedRowAuthorization(new RelationshipId(7), tenant))
                : List.<RelatedRowAuthorization>of();

        var operations = List.of(
                new MutationOperation(customer, MutationKind.CREATE, List.of(set(12, 7), set(13, "open")), null,
                        null, List.of(new FieldId(11)), new MutationRowRules(null, List.of(), tenant)),
                new MutationOperation(order, MutationKind.CREATE,
                        List.of(MutationFieldValue.fromPrevious(new ColumnId(123), 0, new FieldId(11)), set(22, 7)),
                        null, null, null, new MutationRowRules(null, List.of(), tenant)),
                new MutationOperation(customer, MutationKind.UPDATE, List.of(set(14, 10)),
                        "unfiltered update".equals(batch) ? null : open, null, null,
                        new MutationRowRules(tenant, List.of(), tenant)),
                new MutationOperation(order, MutationKind.DELETE, List.of(), five, null, null,
                        new MutationRowRules(tenant, relatedRules, null)),
                new MutationOperation(customer, MutationKind.UPSERT, List.of(set(11, 1), set(13, "open")), null,
                        "upsert without conflict".equals(batch) ? null : List.of(new ColumnId(111)), null,
                        new MutationRowRules(tenant, List.of(), tenant)));
        return new ExecutionMutationIR(operations,
                List.of(new MutationDependency(0, 1, new FieldId(11), new ColumnId(123))), List.of());
    }

    private static MutationConformance.Manifest manifest(String batch, String authorization) {
        return MutationConformance.Manifest.from(
                ir(batch), new SemanticPlanAuthorizationBinding("test-contract", authorization));
    }

    private static MutationConformance.Description description(JsonNode d) {
        var steps = new ArrayList<Step>();
        for (var s : d.get("steps")) {
            steps.add(new Step(
                    s.get("kind").asText(), s.get("object").asText(),
                    assignments(s.get("assignments")), assignments(s.get("onConflict")),
                    predicate(s.get("condition")), predicate(s.get("newValueRule")),
                    strings(s.get("conflictColumns")), strings(s.get("returning"))));
        }
        return new MutationConformance.Description(
                d.get("atomic").asBoolean(), strings(d.get("objects")), strings(d.get("functions")), steps);
    }

    private static List<Assignment> assignments(JsonNode array) {
        var values = new ArrayList<Assignment>();
        array.forEach(a -> values.add(new Assignment(a.get(0).asText(), operand(a.get(1)))));
        return values;
    }

    private static Predicate predicate(JsonNode p) {
        if (p.isNull()) return null;
        var children = new ArrayList<Predicate>();
        if (p.has("children")) p.get("children").forEach(x -> children.add(predicate(x)));
        return new Predicate(p.get("kind").asText(), children, operand(p.get("left")), operand(p.get("right")));
    }

    private static Operand operand(JsonNode o) {
        return o == null ? null : new Operand(o.get("kind").asText(), o.get("node").asInt(), o.get("text").asText());
    }

    private static List<String> strings(JsonNode array) {
        var values = new ArrayList<String>();
        array.forEach(x -> values.add(x.asText()));
        return values;
    }
}
