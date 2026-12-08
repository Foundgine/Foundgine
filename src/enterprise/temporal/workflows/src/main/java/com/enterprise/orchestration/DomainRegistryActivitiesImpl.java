package com.enterprise.orchestration;

import com.enterprise.orchestration.semantic.ComposedVocabulary;

public final class DomainRegistryActivitiesImpl implements DomainRegistryActivities {
    private final DomainRegistry registry;

    public DomainRegistryActivitiesImpl() { this(ComposedVocabulary.load()); }
    public DomainRegistryActivitiesImpl(ComposedVocabulary vocabulary) {
        this.registry = new DomainRegistry(vocabulary.domainQueues());
    }

    @Override public DomainRegistry domains() { return registry; }
}
