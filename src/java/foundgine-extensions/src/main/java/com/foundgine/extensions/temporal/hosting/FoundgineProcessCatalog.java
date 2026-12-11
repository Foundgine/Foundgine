package com.foundgine.extensions.temporal.hosting;

import com.foundgine.extensions.temporal.contracts.FoundgineProcessDefinition;
import com.foundgine.runtime.configuration.FoundgineYamlFederationPlan;
import java.util.*;

/** Server-side process catalog. Application workflow declarations are selected from the shared compiled plan. */
public final class FoundgineProcessCatalog {
    private final Map<String, FoundgineProcessDefinition> definitions = new LinkedHashMap<>();
    private final Map<String, FederatedRegistration> federated = new LinkedHashMap<>();

    public synchronized FoundgineProcessCatalog add(FoundgineProcessDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        if (definition.steps().isEmpty()) throw new IllegalArgumentException("A process needs at least one step.");
        if (definition.steps().stream().map(s -> s.name()).distinct().count() != definition.steps().size())
            throw new IllegalArgumentException("Step names must be unique within a process.");
        if (federated.containsKey(definition.name()) || definitions.putIfAbsent(definition.name(), definition) != null)
            throw new IllegalArgumentException("Process '" + definition.name() + "' is already registered.");
        return this;
    }

    public synchronized FoundgineProcessCatalog addFederatedWorkflow(FoundgineYamlFederationPlan plan,
            String workflowName, String workflowVersion, IFoundgineTemporalPlanBindingResolver resolver) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(resolver, "resolver");
        var workflow = plan.workflows().stream().filter(w -> w.name().equals(workflowName)
                && w.version().equals(workflowVersion)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Compiled federation plan does not contain workflow '"
                        + workflowName + "@" + workflowVersion + "'."));
        if (definitions.containsKey(workflowName) || federated.putIfAbsent(workflowName,
                new FederatedRegistration(plan, workflowName, workflowVersion, resolver)) != null)
            throw new IllegalArgumentException("Process '" + workflowName + "' is already registered.");
        return this;
    }

    public synchronized Optional<FoundgineProcessDefinition> tryGet(String name) {
        return Optional.ofNullable(name == null ? null : definitions.get(name));
    }
    public synchronized Optional<FederatedRegistration> tryGetFederated(String name) {
        return Optional.ofNullable(name == null ? null : federated.get(name));
    }
    public synchronized Collection<String> names() {
        var result = new ArrayList<>(definitions.keySet()); result.addAll(federated.keySet()); return List.copyOf(result);
    }

    public record FederatedRegistration(FoundgineYamlFederationPlan plan, String workflowName,
            String workflowVersion, IFoundgineTemporalPlanBindingResolver bindingResolver) {}
}
