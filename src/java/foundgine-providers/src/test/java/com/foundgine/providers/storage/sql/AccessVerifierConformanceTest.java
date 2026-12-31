package com.foundgine.providers.storage.sql;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.AccessConformance.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.query.*;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Runs the cases shared with C# (src/conformance/access-verifier-vectors.json). */
class AccessVerifierConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theGateReachesTheSharedVerdicts() throws Exception {
        var vectors = vectors();
        assertFalse(vectors.get("cases").isEmpty());
        for (JsonNode item : vectors.get("cases")) {
            String name = item.get("name").asText();
            String expected = item.get("expected").asText();
            var gate = gate(vectors, item);
            var artifact = new Artifact(item.get("description").toString());
            var manifest = manifest("test-authorization");

            if (!expected.equals("approved")) {
                var refused = assertThrows(RejectedException.class,
                        () -> gate.approve("test", manifest, artifact, approved(vectors)), name);
                assertEquals(expected, refused.code(), name);
                continue;
            }
            var approval = assertDoesNotThrow(
                    () -> gate.approve("test", manifest, artifact, approved(vectors)), name);
            gate.ensureApproved(approval, manifest, artifact, approved(vectors));
        }
    }

    @Test
    void dispatchComparesTheContextBoundValues() throws Exception {
        var vectors = vectors();
        var base = vectors.get("cases").get(0);
        assertFalse(vectors.get("dispatch").isEmpty());
        for (JsonNode item : vectors.get("dispatch")) {
            String name = item.get("name").asText();
            Integer limit = item.get("limit").isNull() ? null : item.get("limit").asInt();
            Integer offset = item.get("offset").isNull() ? null : item.get("offset").asInt();

            var node = (ObjectNode) base.get("description").deepCopy();
            node.set("limit", bound(ExecutionContextKeys.PAGINATION_LIMIT));
            if (offset != null) node.set("offset", bound(ExecutionContextKeys.PAGINATION_OFFSET));
            var artifact = new Artifact(node.toString());
            var manifest = manifest("test-authorization", limit, offset);
            var gate = gate(vectors, base);
            var approval = gate.approve("test", manifest, artifact, approved(vectors));

            var context = context(item.get("values"));
            String expected = item.get("expected").asText();
            if (expected.equals("approved"))
                assertDoesNotThrow(() -> gate.ensureApproved(approval, manifest, artifact, context), name);
            else
                code(expected, () -> gate.ensureApproved(approval, manifest, artifact, context));
            // Without a context nothing can be compared.
            code("access.page.mismatch", () -> gate.ensureApproved(approval, manifest, artifact));
        }
    }

    @Test
    void approvalNeedsEveryContextValueTheArtifactBinds() throws Exception {
        var vectors = vectors();
        var item = vectors.get("cases").get(0);
        var artifact = new Artifact(item.get("description").toString());
        var manifest = manifest("test-authorization");

        code("access.context.missing", () -> gate(vectors, item).approve("test", manifest, artifact));
        code("access.context.unsupported", () -> gate(vectors, item).approve("test", manifest, artifact,
                new ExecutionContext(Map.of("context.TenantId", List.of(7)))));
    }

    @Test
    void theReturnedContextDoesNotFollowTheCallersValues() throws Exception {
        var vectors = vectors();
        var item = vectors.get("cases").get(0);
        var gate = gate(vectors, item);
        var artifact = new Artifact(item.get("description").toString());
        var manifest = manifest("test-authorization");
        var values = new LinkedHashMap<String, Object>(Map.of("context.TenantId", 7));
        var context = new ExecutionContext(values);
        var approval = gate.approve("test", manifest, artifact, context);

        var checkedContext = gate.ensureApproved(approval, manifest, artifact, context);
        values.put("context.TenantId", 8);

        assertEquals(7, checkedContext.effectiveValues().get("context.TenantId"));
        assertThrows(UnsupportedOperationException.class,
                () -> checkedContext.effectiveValues().put("context.TenantId", 8));
        code("access.context.mismatch", () -> gate.ensureApproved(approval, manifest, artifact, context));
    }

    private static ExecutionContext approved(JsonNode vectors) {
        return context(vectors.get("approvalContext"));
    }

    private static ExecutionContext context(JsonNode source) {
        var values = new LinkedHashMap<String, Object>();
        source.fields().forEachRemaining(x -> values.put(
                x.getKey(),
                x.getValue().isNull() ? null
                        : x.getValue().isTextual() ? x.getValue().asText() : (Object) x.getValue().numberValue()));
        return new ExecutionContext(values);
    }

    private static ObjectNode bound(String key) {
        return JSON.createObjectNode().put("kind", "context").put("node", 0).put("text", key);
    }

    @Test
    void anApprovalCoversOneGateArtifactAndAuthority() throws Exception {
        var vectors = vectors();
        var item = vectors.get("cases").get(0);
        var gate = gate(vectors, item);
        var artifact = new Artifact(item.get("description").toString());
        var manifest = manifest("test-authorization");
        var approval = gate.approve("test", manifest, artifact, approved(vectors));

        // A provider that builds its own gate cannot get its approval past the host's.
        code("access.approval.foreign",
                () -> gate(vectors, item).ensureApproved(approval, manifest, artifact));
        code("access.approval.mismatch", () -> gate.ensureApproved(approval, manifest("other"), artifact));
        artifact.text += " ";
        code("access.approval.mismatch", () -> gate.ensureApproved(approval, manifest, artifact));
        code("access.inspector.missing", () -> gate.approve("unregistered", manifest, artifact));
        code("access.unprovable",
                () -> gate.approve("test", manifest, new Artifact("not a description"), approved(vectors)));
    }

    private static void code(String expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(RejectedException.class, action).code());
    }

    private static JsonNode vectors() throws Exception {
        return JSON.readTree(Files.readString(Path.of("../../conformance/access-verifier-vectors.json")));
    }

    private static final class Artifact {
        private String text;

        private Artifact(String text) {
            this.text = text;
        }
    }

    private static final class Inspector implements ArtifactInspector {
        public String dialect() {
            return "test";
        }

        public ArtifactDigest digest(Object artifact) {
            return new ArtifactDigest(((Artifact) artifact).text, "");
        }

        public Inspection inspect(Object artifact) {
            try {
                return new Inspection(description(JSON.readTree(((Artifact) artifact).text)), null);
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
        var relationships = new ArrayList<StorageRelationship>();
        for (var r : vectors.get("binding").get("relationships"))
            relationships.add(new StorageRelationship(
                    new RelationshipId(r.get("relationship").asLong()), r.get("parentColumn").asText(),
                    r.get("childColumn").asText(), r.get("optional").asBoolean()));
        return new StorageBinding(entities, relationships);
    }

    private static ExecutionManifest manifest(String authorization) {
        return manifest(authorization, null, null);
    }

    private static ExecutionManifest manifest(String authorization, Integer limit, Integer offset) {
        var rule = AuthorizationPredicate.equal(
                AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("row"), "TenantId"),
                AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("context"), "TenantId"));
        var filter = new SemanticAndFilter(List.of(
                new SemanticFieldFilter(new FieldId(13), SemanticFilterOperator.EQ, "open"),
                new SemanticFieldFilter(new FieldId(14), SemanticFilterOperator.GT, 5)));
        var child = new ExecutionIRNode(2, ExecutionOperation.TRAVERSE, new EntityId(2),
                List.of(new FieldId(21)), new RelationshipId(7), null, List.of(), null, rule, null);
        var root = new ExecutionIRNode(1, ExecutionOperation.SCAN, new EntityId(1), List.of(new FieldId(11)),
                null, null, List.of(child), new SemanticQueryOptions(filter,
                        List.of(new SemanticOrderTerm(new FieldId(11), SemanticSortDirection.ASC)), limit, offset, null),
                rule, null);
        return ExecutionManifest.from(new ExecutionIR(
                root, List.of(), new SemanticPlanAuthorizationBinding("test-contract", authorization)));
    }

    private static List<Order> orders(JsonNode items) {
        var orders = new ArrayList<Order>();
        for (var o : items) orders.add(new Order(o.get("column").asText(), o.get("descending").asBoolean()));
        return orders;
    }

    private static Description description(JsonNode d) {
        var scopes = new ArrayList<Scope>();
        for (var s : d.get("scopes"))
            scopes.add(new Scope(
                    s.get("node").asInt(),
                    s.get("parent").isNull() ? null : s.get("parent").asInt(),
                    s.get("object").asText(),
                    Join.valueOf(s.get("join").asText().replace('-', '_').toUpperCase(Locale.ROOT)),
                    text(s, "parentColumn"),
                    text(s, "childColumn"),
                    predicate(s.get("predicate")),
                    orders(s.get("orderedBy"))));
        var outputs = new ArrayList<Output>();
        for (var o : d.get("outputs"))
            outputs.add(new Output(o.get("name").asText(), o.get("node").asInt(), o.get("column").asText()));
        return new Description(d.get("operation").asText(), strings(d.get("objects")),
                strings(d.get("functions")), scopes, outputs,
                d.has("limit")
                        ? new Operand(d.get("limit").get("kind").asText(), 0, d.get("limit").get("text").asText())
                        : null,
                d.has("offset")
                        ? new Operand(d.get("offset").get("kind").asText(), 0, d.get("offset").get("text").asText())
                        : null);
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

    private static String text(JsonNode node, String name) {
        return node.has(name) ? node.get(name).asText() : null;
    }

    private static List<String> strings(JsonNode array) {
        var values = new ArrayList<String>();
        array.forEach(x -> values.add(x.asText()));
        return values;
    }
}
