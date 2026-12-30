package com.foundgine.core.semantic.resolution;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.intent.*;
import com.foundgine.core.semantic.query.*;

import java.util.*;

/** Converts a committed lexical interpretation into a provider-neutral read intent. */
public final class SemanticLexicalReadIntentGrounder {
    private final SemanticContractSnapshot contract;
    private final SemanticLexicalResolver resolver;

    public SemanticLexicalReadIntentGrounder(
            SemanticContractSnapshot contract, SemanticLexicalResolver resolver) {
        this.contract = Objects.requireNonNull(contract);
        this.resolver = Objects.requireNonNull(resolver);
    }

    public ReadIntent ground(String expression) {
        return ground(expression, () -> false);
    }

    public ReadIntent ground(
            String expression, ISemanticLexicalCandidateSource.CancellationToken cancellation) {
        String normalized = normalizeIntentExpression(expression);
        GroundingDecision decision = resolver.ground(normalized, cancellation);
        if (decision.outcome() != GroundingOutcome.COMMITTED || decision.committed() == null)
            throw new IllegalStateException(
                    "Lexical intent could not be committed: "
                            + decision.outcome()
                            + ". "
                            + decision.reason());
        return buildIntent(decision.committed());
    }

    private static String normalizeIntentExpression(String expression) {
        Set<String> ignored =
                new HashSet<>(
                        Arrays.asList(
                                "show",
                                "display",
                                "list",
                                "find",
                                "get",
                                "give",
                                "return",
                                "fetch",
                                "please",
                                "me",
                                "my",
                                "the",
                                "a",
                                "an",
                                "all",
                                "some",
                                "what",
                                "which",
                                "who",
                                "where",
                                "that",
                                "those",
                                "these",
                                "are",
                                "is",
                                "currently",
                                "current",
                                "from",
                                "with",
                                "for",
                                "of",
                                "to",
                                "in",
                                "on",
                                "and",
                                "by"));
        return Arrays.stream(expression.split("\\s+"))
                .map(x -> x.replaceAll("^[,.;:?!]+|[,.;:?!]+$", ""))
                .filter(x -> !x.isEmpty() && !ignored.contains(x.toLowerCase(Locale.ROOT)))
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private ReadIntent buildIntent(GroundingInterpretation interpretation) {
        SemanticEntity root = contract.get(interpretation.rootEntity());
        var selections = new ArrayList<ReadSelection>();
        var filters = new ArrayList<ReadFilter>();
        // Follow the route that grounding actually scored. Searching again from the root can
        // pick a different, equally legal relationship (Billing instead of Shipping).
        var route = new ArrayList<RelationshipId>();
        EntityId current = root.id();
        for (var step : interpretation.steps()) {
            var c = step.candidate();
            for (var hop : step.bridgingPath()) {
                route.add(hop.relationshipId());
                current = hop.targetEntityId();
            }
            if (c.kind() == SemanticLexicalCandidateKind.RELATIONSHIP
                    || c.kind() == SemanticLexicalCandidateKind.TRAVERSAL) {
                // Move back to the relationship source when this token opens a sibling branch.
                while (!route.isEmpty()
                        && !findRelationshipById(route.get(route.size() - 1)).target().equals(c.sourceEntityId()))
                    route.remove(route.size() - 1);
                if (c.kind() == SemanticLexicalCandidateKind.TRAVERSAL) {
                    route.addAll(traversalPath(c));
                } else {
                    if (c.relationshipId() == null) continue;
                    route.add(c.relationshipId());
                }
                current = c.targetEntityId();
                addSelectionPath(selections, root.id(), route, null);
                continue;
            }
            if (c.kind() == SemanticLexicalCandidateKind.VALUE
                    && (c.fieldId() == null || c.entityId() == null))
                throw new IllegalStateException(
                        "Lexical value '"
                                + c.canonicalName()
                                + "' has no semantic field binding; intent was not committed to"
                                + " execution.");
            if (c.entityId() == null) continue;
            if (!c.entityId().equals(current))
                throw new IllegalStateException(
                        "Grounded route does not reach the owner of '" + c.canonicalName() + "'.");
            if (c.fieldId() == null) continue;
            if (c.kind() == SemanticLexicalCandidateKind.VALUE)
                filters.add(buildValueFilter(route, c.entityId(), c.fieldId(), c.value()));
            addSelectionPath(selections, root.id(), route, c.fieldId());
        }
        if (selections.isEmpty()) selections.add(new ReadSelection(root.identity().name()));
        return new ReadIntent(
                root.name(),
                selections,
                filters.isEmpty()
                        ? null
                        : filters.size() == 1 ? filters.get(0) : new ReadAndFilter(filters),
                List.of(),
                null,
                null,
                null,
                null);
    }

    private ReadFilter buildValueFilter(
            List<RelationshipId> route, EntityId owner, FieldId field, String value) {
        SemanticEntity target = contract.get(owner);
        String fieldName = findField(target, field).name();
        ReadFilter result = new ReadFieldFilter(fieldName, SemanticFilterOperator.EQ, value);
        for (int i = route.size() - 1; i >= 0; i--)
            result =
                    new ReadRelationshipFilter(
                            findRelationshipById(route.get(i)).name(),
                            SemanticRelationshipQuantifier.SOME,
                            result);
        return result;
    }

    private void addSelectionPath(
            List<ReadSelection> selections,
            EntityId rootId,
            List<RelationshipId> route,
            FieldId field) {
        if (route.isEmpty()) {
            if (field == null) return;
            String name = findField(contract.get(rootId), field).name();
            if (selections.stream()
                    .noneMatch(x -> x.field() != null && x.field().equalsIgnoreCase(name)))
                selections.add(new ReadSelection(name));
            return;
        }
        List<ReadSelection> current = selections;
        for (int i = 0; i < route.size(); i++) {
            var rel = findRelationshipById(route.get(i));
            var existing =
                    current.stream()
                            .filter(
                                    x ->
                                            x.relationship() != null
                                                    && x.relationship()
                                                            .equalsIgnoreCase(rel.name()))
                            .findFirst()
                            .orElse(null);
            if (existing == null) {
                existing = new ReadSelection(null, rel.name(), List.of());
                current.add(existing);
            }
            int idx = current.indexOf(existing);
            var children = new ArrayList<>(existing.effectiveChildren());
            // A relationship token establishes the path only. Do not implicitly
            // project the target identity when no field was explicitly grounded.
            // The identity can still be selected when it is explicitly requested
            // and supplied as the grounded field binding.
            if (i == route.size() - 1 && field != null) {
                var target = contract.get(rel.target());
                String fieldName = findField(target, field).name();
                if (children.stream()
                        .noneMatch(x -> x.field() != null && x.field().equalsIgnoreCase(fieldName)))
                    children.add(new ReadSelection(fieldName));
            }
            var replacement =
                    new ReadSelection(existing.field(), existing.relationship(), children);
            current.set(idx, replacement);
            current = children;
        }
    }

    private SemanticRelationship findRelationshipById(RelationshipId id) {
        return contract.entities().stream()
                .flatMap(x -> x.relationships().stream())
                .filter(x -> x.id().equals(id))
                .findFirst()
                .orElseThrow(
                        () ->
                                new IllegalStateException(
                                        "Semantic relationship " + id + " is not defined."));
    }

    private List<RelationshipId> traversalPath(SemanticLexicalCandidate c) {
        return contract.traversals().stream()
                .filter(x -> x.source().equals(c.sourceEntityId()))
                .filter(x -> x.name().equals(c.canonicalName()))
                .findFirst()
                .orElseThrow(
                        () ->
                                new IllegalStateException(
                                        "Semantic traversal '"
                                                + c.canonicalName()
                                                + "' is not defined."))
                .path();
    }

    private SemanticField findField(SemanticEntity entity, FieldId id) {
        return entity.fields().stream()
                .filter(x -> x.id().equals(id))
                .findFirst()
                .orElseGet(
                        () -> {
                            if (entity.identity().fieldId().equals(id))
                                return new SemanticField(
                                        entity.identity().fieldId(),
                                        entity.identity().name(),
                                        Object.class);
                            throw new IllegalStateException(
                                    "Field " + id + " is not defined on '" + entity.name() + "'.");
                        });
    }
}
