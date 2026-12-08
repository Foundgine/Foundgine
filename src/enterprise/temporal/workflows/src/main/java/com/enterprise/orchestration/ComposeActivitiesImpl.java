package com.enterprise.orchestration;

import com.enterprise.orchestration.semantic.ComposedVocabulary;

public final class ComposeActivitiesImpl implements ComposeActivities {
    private final ComposedVocabulary vocabulary;

    public ComposeActivitiesImpl() { this(ComposedVocabulary.load()); }
    public ComposeActivitiesImpl(ComposedVocabulary vocabulary) { this.vocabulary = vocabulary; }

    @Override public InboundIntent.Composition compose(InboundIntent.Request request) {
        try {
            return new InboundIntent.Composition(new IntentComposer(vocabulary).compose(request), vocabulary.fingerprint(), null);
        } catch (IntentComposer.ComposeException e) {
            return new InboundIntent.Composition(null, vocabulary.fingerprint(), e.getMessage()); // not retryable
        }
    }
}
