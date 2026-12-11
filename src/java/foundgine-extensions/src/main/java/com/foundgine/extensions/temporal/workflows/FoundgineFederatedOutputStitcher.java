package com.foundgine.extensions.temporal.workflows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.foundgine.extensions.temporal.contracts.*;
import java.util.*;

/** Deterministic, I/O-free join using identity anchors and output projections from the compiled YAML plan. */
public final class FoundgineFederatedOutputStitcher {
    private static final ObjectMapper JSON = new ObjectMapper();
    private FoundgineFederatedOutputStitcher() {}

    public static String stitch(FoundgineProcessDefinition definition, Map<String, String> outputs) {
        var workflow = Objects.requireNonNull(definition.federation(), "Compiled federation context is required.");
        var anchors = new TreeMap<String, FoundgineFederatedIdentityAnchor>(String.CASE_INSENSITIVE_ORDER);
        for (var anchor : workflow.identityAnchors()) {
            if (anchors.putIfAbsent(anchor.domain(), anchor) != null)
                throw new IllegalStateException("Duplicate identity anchor for domain '" + anchor.domain() + "'.");
        }
        if (anchors.size() != workflow.domains().size() || anchors.size() < 2
                || workflow.domains().stream().anyMatch(d -> !anchors.containsKey(d)))
            throw new IllegalStateException("Federation identity anchors are incomplete.");

        var resultSets = new ArrayList<CapabilityRows>();
        for (var step : definition.steps()) {
            var grounding = step.grounding();
            if (grounding == null) throw new IllegalStateException("Federated step '" + step.name() + "' has no grounded provenance.");
            var anchor = anchors.get(grounding.domain());
            if (anchor == null) throw new IllegalStateException("No identity anchor for domain '" + grounding.domain() + "'.");
            var json = outputs.get(step.name());
            if (json == null || json.isBlank()) throw new IllegalStateException("Federated step '" + step.name() + "' returned no result.");
            try {
                var root = JSON.readTree(json);
                var envelopes = root.isArray() ? root : JSON.createArrayNode().add(root);
                if (envelopes.isEmpty()) throw new IllegalStateException("Federated step '" + step.name() + "' returned no capability envelopes.");
                for (var envelope : envelopes) {
                    var domain = required(envelope, "domain", step.name());
                    var capability = required(envelope, "capability", step.name());
                    var fingerprint = required(envelope, "metadataFingerprint", step.name());
                    var identityProperty = required(envelope, "identityProperty", step.name());
                    boolean allowedCapability = grounding.capabilities().isEmpty()
                            ? capability.equals(grounding.capability())
                            : grounding.capabilities().contains(domain + "." + capability);
                    if (!domain.equalsIgnoreCase(grounding.domain()) || !allowedCapability)
                        throw new IllegalStateException("Federated step '" + step.name() + "' returned a capability outside its grounded subworkflow.");
                    if (!fingerprint.equalsIgnoreCase(grounding.metadataFingerprint()))
                        throw new IllegalStateException("Federated step '" + step.name() + "' returned stale metadata.");
                    if (!identityProperty.equals(anchor.property()))
                        throw new IllegalStateException("Federated step '" + step.name() + "' used identity property '" + identityProperty
                                + "', expected YAML anchor '" + anchor.property() + "'.");
                    var rows = envelope.get("rows");
                    if (rows == null || !rows.isArray()) throw new IllegalStateException("Federated step '" + step.name() + "' must return a rows array.");
                    var indexed = new TreeMap<String, JsonNode>();
                    for (var row : rows) {
                        var id = row.get(anchor.property());
                        if (id == null || !(id.isTextual() || id.isNumber()))
                            throw new IllegalStateException("Federated step '" + step.name() + "' row lacks scalar identity '" + anchor.property() + "'.");
                        if (indexed.putIfAbsent(scalar(id), row.deepCopy()) != null)
                            throw new IllegalStateException("Federated step '" + step.name() + "' returned duplicate identity '" + scalar(id) + "'.");
                    }
                    resultSets.add(new CapabilityRows(domain, capability, indexed));
                }
            } catch (java.io.IOException ex) {
                throw new IllegalStateException("Federated step '" + step.name() + "' returned invalid JSON.", ex);
            }
        }
        if (resultSets.isEmpty()) throw new IllegalStateException("Federation produced no capability results.");
        var identities = new TreeSet<String>();
        if ("intersect".equals(workflow.combine())) {
            identities.addAll(resultSets.getFirst().rows().keySet());
            for (var set : resultSets.subList(1, resultSets.size())) identities.retainAll(set.rows().keySet());
        } else if ("union".equals(workflow.combine()) || "merge".equals(workflow.combine())) {
            resultSets.forEach(set -> identities.addAll(set.rows().keySet()));
        } else throw new IllegalStateException("Unsupported federation combine mode '" + workflow.combine() + "'.");

        var projected = JSON.createArrayNode();
        for (var identity : identities) {
            var output = JSON.createObjectNode();
            for (var field : workflow.outputFields()) {
                if ("identity".equals(field.from())) { output.put(field.name(), identity); continue; }
                var parts = field.from().split("\\.", 3);
                if (parts.length != 3) throw new IllegalStateException("Invalid output source '" + field.from() + "'.");
                var matches = resultSets.stream().filter(r -> r.domain().equalsIgnoreCase(parts[0])
                        && r.capability().equals(parts[1])).toList();
                if (matches.size() > 1) throw new IllegalStateException("Output field '" + field.name() + "' resolves to multiple executed capabilities.");
                var row = matches.isEmpty() ? null : matches.getFirst().rows().get(identity);
                if (row == null || row.get(parts[2]) == null) output.putNull(field.name());
                else output.set(field.name(), row.get(parts[2]).deepCopy());
            }
            projected.add(output);
        }
        try { return JSON.writeValueAsString(projected); }
        catch (java.io.IOException ex) { throw new IllegalStateException("Could not serialize federated output.", ex); }
    }

    private static String required(JsonNode node, String property, String step) {
        var value = node.get(property);
        if (value == null || !value.isTextual() || value.asText().isBlank())
            throw new IllegalStateException("Federated step '" + step + "' result is missing '" + property + "'.");
        return value.asText();
    }
    private static String scalar(JsonNode value) { return value.isTextual() ? value.asText() : value.asText(); }
    private record CapabilityRows(String domain, String capability, Map<String, JsonNode> rows) {}
}
