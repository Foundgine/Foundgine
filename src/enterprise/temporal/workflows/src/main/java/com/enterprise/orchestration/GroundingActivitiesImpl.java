package com.enterprise.orchestration;

import com.enterprise.orchestration.semantic.ComposedVocabulary;

/** Pure grounding over the composed CRM+ERP vocabulary. Executed as a Temporal local activity so the immutable decision snapshot is recorded in history. */
public final class GroundingActivitiesImpl implements GroundingActivities {
    private final LexicalGrounder grounder;

    public GroundingActivitiesImpl() { this(ComposedVocabulary.load()); }
    public GroundingActivitiesImpl(ComposedVocabulary vocabulary) { this.grounder = new LexicalGrounder(vocabulary); }

    @Override public GroundedIntent.GroundingSnapshot ground(GroundedIntent.GroundingRequest request) {
        if (request == null) throw new IllegalArgumentException("Grounding request is required.");
        var g = grounder.ground(request.text(), request.tenantId(), request.correlationId());
        return new GroundedIntent.GroundingSnapshot(g.status(), g.normalized(), g.concept(), g.customerName(),
                g.candidates(), g.trace(), g.plan(), g.message());
    }
}
