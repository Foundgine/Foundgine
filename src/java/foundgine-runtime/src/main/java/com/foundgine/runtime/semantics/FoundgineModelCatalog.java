package com.foundgine.runtime.semantics;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.SemanticVersionSet;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import java.util.*;

/** Immutable model catalog. Labels are human identifiers; fingerprints remain the approval/integrity identity. */
public final class FoundgineModelCatalog implements IFoundgineModelCatalog {
    private final Map<String, FoundgineModelRegistration> models;
    private final String defaultLabel;

    public FoundgineModelCatalog(Map<String, SemanticModel> definitions, String defaultLabel) {
        this(definitions, defaultLabel, Map.of());
    }

    public FoundgineModelCatalog(Map<String, SemanticModel> definitions, String defaultLabel,
            Map<String, ISemanticAuthorizationPolicy> authorizationPolicies) {
        this(definitions, defaultLabel, authorizationPolicies, Map.of());
    }

    public FoundgineModelCatalog(Map<String, SemanticModel> definitions, String defaultLabel,
            Map<String, ISemanticAuthorizationPolicy> authorizationPolicies,
            Map<String, FoundgineMutationConfiguration> mutationConfigurations) {
        Objects.requireNonNull(definitions, "definitions");
        this.defaultLabel = requireLabel(defaultLabel);
        Map<String, FoundgineModelRegistration> entries = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        definitions.forEach((rawLabel, model) -> {
            String label = requireLabel(rawLabel);
            Objects.requireNonNull(model, "model");
            SemanticModel labelled = model.withVersionLabel(label).freeze();
            if (entries.putIfAbsent(label, new FoundgineModelRegistration(
                    label, labelled, SemanticVersionSet.forModel(labelled))) != null)
                throw new IllegalArgumentException("Semantic model label '" + label + "' is registered more than once.");
        });
        if (!entries.containsKey(this.defaultLabel))
            throw new IllegalArgumentException("Default semantic model '" + this.defaultLabel + "' is not registered.");
        Objects.requireNonNull(authorizationPolicies, "authorizationPolicies").forEach((label, policy) -> {
            FoundgineModelRegistration registration = entries.get(requireLabel(label));
            if (registration == null)
                throw new IllegalArgumentException("Authorization policy references unknown semantic model '" + label + "'.");
            entries.put(registration.label(), new FoundgineModelRegistration(
                    registration.label(), registration.model(), registration.versions(), Objects.requireNonNull(policy, "policy"),
                    registration.mutationSchema(), registration.mutationProvider()));
        });
        Objects.requireNonNull(mutationConfigurations, "mutationConfigurations").forEach((label, configuration) -> {
            FoundgineModelRegistration registration = entries.get(requireLabel(label));
            if (registration == null)
                throw new IllegalArgumentException("Mutation configuration references unknown semantic model '" + label + "'.");
            Objects.requireNonNull(configuration, "configuration");
            entries.put(registration.label(), new FoundgineModelRegistration(
                    registration.label(), registration.model(), registration.versions(), registration.authorizationPolicy(),
                    configuration.schema(), configuration.provider()));
        });
        this.models = Collections.unmodifiableMap(entries);
    }

    private static String requireLabel(String value) {
        if (value == null || value.trim().isEmpty() || value.trim().length() > 128
                || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("A model version label must be non-empty, at most 128 characters, and contain no control characters.");
        return value.trim();
    }

    @Override public String defaultLabel() { return defaultLabel; }
    @Override public Set<String> labels() { return models.keySet(); }
    @Override public FoundgineModelRegistration get(String label) {
        FoundgineModelRegistration value = models.get(requireLabel(label));
        if (value == null) throw new NoSuchElementException("Semantic model '" + label + "' is not registered.");
        return value;
    }
    @Override public FoundgineModelRegistration getDefault() { return get(defaultLabel); }
}
