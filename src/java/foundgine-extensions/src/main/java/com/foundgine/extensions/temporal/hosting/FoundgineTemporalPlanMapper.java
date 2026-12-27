package com.foundgine.extensions.temporal.hosting;

import com.foundgine.extensions.temporal.contracts.*;
import com.foundgine.runtime.configuration.FoundgineYamlFederationPlan;
import com.foundgine.workflow.IntentComposition;
import java.util.*;

/**
 * Compiles the grounded Java intent plan against the shared, already-compiled YAML federation plan.
 * This class deliberately does not parse YAML or maintain a Java federation schema.
 */
public final class FoundgineTemporalPlanMapper {
    private FoundgineTemporalPlanMapper() {}

    /** Maps a grounded plan without a federation declaration. */
    public static FoundgineProcessDefinition map(String processName, IntentComposition.Plan plan,
            IFoundgineTemporalPlanBindingResolver resolver) {
        if (processName == null || processName.isBlank()) throw new IllegalArgumentException("Process name is required.");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(resolver, "resolver");
        if (plan.steps() == null || plan.steps().isEmpty() || plan.steps().size() > IntentComposition.MAX_REQUIREMENTS)
            throw new IllegalArgumentException("A grounded Temporal plan must contain 1 to "
                    + IntentComposition.MAX_REQUIREMENTS + " steps.");
        if (plan.metadata() == null)
            throw new IllegalArgumentException("The grounded plan must carry domain metadata snapshots.");
        var metadata = new HashMap<String, IntentComposition.MetadataSnapshot>();
        for (var snapshot : plan.metadata()) {
            if (metadata.putIfAbsent(snapshot.domain().toLowerCase(Locale.ROOT), snapshot) != null)
                throw new IllegalArgumentException("Grounded plan contains duplicate domain metadata snapshots.");
        }
        var seen = new HashSet<String>();
        var steps = new ArrayList<FoundgineProcessStep>();
        for (var step : plan.steps()) {
            if (step == null || step.id() == null || step.id().isBlank() || !seen.add(step.id()))
                throw new IllegalArgumentException("Grounded step IDs must be non-empty and unique.");
            if (!"subworkflow".equals(step.kind()))
                throw new IllegalArgumentException("Grounded step '" + step.id() + "' is not an executable subworkflow.");
            var snapshot = step.domain() == null ? null : metadata.get(step.domain().toLowerCase(Locale.ROOT));
            if (snapshot == null || !Objects.equals(snapshot.fingerprint(), step.metadataFingerprint()))
                throw new IllegalArgumentException("Grounded step '" + step.id() + "' does not match pinned domain metadata.");
            if (step.dependsOn() == null || step.dependsOn().stream().anyMatch(d -> d.equals(step.id()) || !seen.contains(d))
                    || new HashSet<>(step.dependsOn()).size() != step.dependsOn().size())
                throw new IllegalArgumentException("Grounded step '" + step.id() + "' has an unknown, forward, or duplicate dependency.");
            var binding = resolver.resolve(step);
            if (binding == null)
                throw new IllegalArgumentException("No host execution binding for " + step.domain() + "/"
                        + step.capability() + "@" + step.version());
            var grounding = new FoundgineGroundedStepContext(step.domain(), step.kind(), step.capability(),
                    step.version(), step.businessService(), step.dependsOn(), step.capabilities(),
                    step.requiredClaims(), step.metadataFingerprint());
            steps.add(new FoundgineProcessStep(step.id(), binding.operation(), binding.compensationOperation(),
                    binding.requiresApproval(), binding.approvalTimeout(), binding.integration(), grounding,
                    binding.allowInitiatorApproval()));
        }
        return new FoundgineProcessDefinition(processName, steps,
                plan.metadata().stream().map(s -> new FoundgineDomainMetadataStatus(
                        s.domain(), s.metadataVersion(), s.fingerprint())).toList());
    }

    public static FoundgineProcessDefinition map(FoundgineYamlFederationPlan federation,
            String workflowName, String workflowVersion, IntentComposition.Plan plan,
            IFoundgineTemporalPlanBindingResolver resolver) {
        Objects.requireNonNull(federation, "federation");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(resolver, "resolver");
        if (workflowName == null || workflowName.isBlank() || workflowVersion == null || workflowVersion.isBlank())
            throw new IllegalArgumentException("Workflow name and version are required.");
        var workflow = federation.workflows().stream()
                .filter(w -> workflowName.equals(w.name()) && workflowVersion.equals(w.version()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "Compiled federation plan does not contain workflow '" + workflowName + "@" + workflowVersion + "'."));
        validateWorkflow(federation, workflow, plan);
        if (plan.steps() == null || plan.steps().isEmpty() || plan.steps().size() > workflow.maxSteps())
            throw new IllegalArgumentException("Grounded plan exceeds the workflow's declared step limit.");
        var definition = map(workflowName, plan, resolver);
        if (definition.steps().stream().anyMatch(s -> s.name().equals(workflow.outputEntity())))
            throw new IllegalArgumentException("A grounded step cannot collide with the federated output entity.");
        var anchors = subjectIdentity(federation, workflow).anchors().stream().map(a -> new FoundgineFederatedIdentityAnchor(
                        a.domain(), a.model(), a.version(), a.property())).toList();
        var context = new FoundgineFederatedWorkflowContext(workflow.name(), workflow.version(),
                workflow.intentName(), workflow.intentDescription(), workflow.subjectIdentity(),
                workflow.subjectDomain(), workflow.subjectCapability(), workflow.domains(), workflow.executionMode(),
                workflow.combine(), workflow.maxSteps(), workflow.outputEntity(),
                workflow.outputFields().stream().map(f -> new FoundgineFederatedOutputField(f.name(), f.from())).toList(), anchors);
        return new FoundgineProcessDefinition(definition.name(), definition.steps(),
                definition.expectedDomainMetadata(), context);
    }

    private static void validateWorkflow(FoundgineYamlFederationPlan federation,
            FoundgineYamlFederationPlan.FederatedWorkflow workflow, IntentComposition.Plan plan) {
        if (workflow.maxSteps() < 1 || workflow.maxSteps() > 64 || workflow.domains().size() < 2
                || workflow.domains().stream().map(x -> x.toLowerCase(Locale.ROOT)).distinct().count() != workflow.domains().size()
                || !workflow.domains().stream().anyMatch(d -> d.equalsIgnoreCase(workflow.subjectDomain()))
                || workflow.outputFields().isEmpty() || workflow.outputFields().stream().map(FoundgineYamlFederationPlan.OutputField::name).distinct().count() != workflow.outputFields().size())
            throw new IllegalArgumentException("Compiled federation workflow declaration is incomplete or inconsistent.");
        var identity = subjectIdentity(federation, workflow);
        if (identity.anchors().size() != workflow.domains().size()
                || identity.anchors().stream().map(a -> a.domain().toLowerCase(Locale.ROOT)).distinct().count() != identity.anchors().size()
                || workflow.domains().stream().anyMatch(d -> identity.anchors().stream().noneMatch(a -> a.domain().equalsIgnoreCase(d))))
            throw new IllegalArgumentException("Federation workflow requires exactly one identity anchor per participating domain.");
        if (plan.steps() != null && plan.steps().stream().anyMatch(s -> s != null && !workflow.domains().stream().anyMatch(d -> d.equalsIgnoreCase(s.domain()))))
            throw new IllegalArgumentException("Grounded plan contains a domain outside the compiled federation workflow.");
    }

    /** Both federation compilers resolve a workflow subject by identity name, ignoring case. */
    private static FoundgineYamlFederationPlan.FederatedIdentity subjectIdentity(FoundgineYamlFederationPlan federation,
            FoundgineYamlFederationPlan.FederatedWorkflow workflow) {
        return federation.identities().stream()
                .filter(i -> i.name().equalsIgnoreCase(workflow.subjectIdentity()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "Compiled federation plan does not declare subject identity '" + workflow.subjectIdentity() + "'."));
    }
}
