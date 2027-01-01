package com.foundgine.providers.gateway.approvals;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.SemanticSelection;
import com.foundgine.core.semantic.query.SemanticFieldFilter;
import com.foundgine.core.semantic.query.SemanticFilterOperator;
import com.foundgine.core.semantic.query.SemanticQueryOptions;
import com.foundgine.runtime.PlanApproval;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * A test-only serializer covering just what these tests send: flat field selections, one string field filter and a
 * limit. It refuses anything else. {@code onDecode} lets a test imitate a serializer that loses information.
 */
final class JsonPlans implements FoundgineGatewayExportPlanCodec {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final UnaryOperator<SemanticQueryOptions> onDecode;

    JsonPlans(UnaryOperator<SemanticQueryOptions> onDecode) {
        this.onDecode = onDecode;
    }

    @Override public String encodePlan(PlanApproval plan) {
        var request = plan.request();
        var options = request.options();
        if (request.security() != null || !(options.filter() instanceof SemanticFieldFilter filter)
                || !(filter.value() instanceof String value) || !options.effectiveOrder().isEmpty()
                || options.offset() != null || options.after() != null || options.relatedAuthorization() != null)
            throw new UnsupportedOperationException("Not supported by this test serializer.");
        var node = JSON.createObjectNode();
        node.put("root", request.root().value());
        var fields = node.putArray("fields");
        for (var selection : request.selections()) {
            if (selection.field() == null || !selection.children().isEmpty())
                throw new UnsupportedOperationException("Not supported by this test serializer.");
            fields.add(selection.field().value());
        }
        node.put("filterField", filter.field().value());
        node.put("operator", filter.operator().name());
        node.put("value", value);
        node.put("limit", options.limit());
        node.put("approvalId", plan.approvalId());
        node.put("fingerprint", plan.planFingerprint());
        node.put("modelVersion", plan.semanticModelVersion());
        node.putArray("versions").add(plan.capabilityContractVersion()).add(plan.capabilityVersion())
                .add(plan.intentVersion()).add(plan.planVersion());
        node.put("approvedBy", plan.approvedBy());
        node.put("approvedAt", plan.approvedAt().toString());
        return node.toString();
    }

    @Override public PlanApproval decodePlan(String payload) {
        JsonNode node;
        try {
            node = JSON.readTree(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        var selections = new ArrayList<SemanticSelection>();
        node.get("fields").forEach(f -> selections.add(
                new SemanticSelection(new FieldId(f.longValue()), null, List.of())));
        var options = new SemanticQueryOptions(new SemanticFieldFilter(new FieldId(node.get("filterField").longValue()),
                SemanticFilterOperator.valueOf(node.get("operator").textValue()), node.get("value").textValue()),
                List.of(), node.get("limit").intValue(), null, null);
        var versions = node.get("versions");
        return new PlanApproval(
                new SemanticRequest(new EntityId(node.get("root").longValue()), selections, onDecode.apply(options), null),
                node.get("approvalId").textValue(), node.get("fingerprint").textValue(),
                node.get("modelVersion").textValue(), versions.get(0).intValue(), versions.get(1).intValue(),
                versions.get(2).intValue(), versions.get(3).intValue(), node.get("approvedBy").textValue(),
                Instant.parse(node.get("approvedAt").textValue()));
    }
}
