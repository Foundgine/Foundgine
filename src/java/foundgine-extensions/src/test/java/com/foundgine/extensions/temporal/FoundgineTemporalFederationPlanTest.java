package com.foundgine.extensions.temporal;

import com.foundgine.extensions.temporal.hosting.*;
import com.foundgine.extensions.temporal.workflows.FoundgineFederatedOutputStitcher;
import com.foundgine.runtime.configuration.FoundgineYamlFederationPlan;
import com.foundgine.workflow.IntentComposition;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class FoundgineTemporalFederationPlanTest {
    @Test
    void mapsTheSharedCompiledPlanAndPreservesDependencyAndDomainProvenance() {
        var compiled = compiledPlan();
        var grounded = new IntentComposition.Plan("source-fingerprint", List.of(
                new IntentComposition.MetadataSnapshot("crm", "v1", "a".repeat(64)),
                new IntentComposition.MetadataSnapshot("finance", "v2", "b".repeat(64))),
                List.of(
                    new IntentComposition.Step("customer", "crm", "subworkflow", "customer", "1",
                            "customer-service", List.of(), List.of("crm.customer"), List.of("customer:read"),
                            null, null, "a".repeat(64)),
                    new IntentComposition.Step("balance", "finance", "subworkflow", "balance", "2",
                            null, List.of("customer"), List.of("finance.balance"), List.of("balance:read"),
                            null, null, "b".repeat(64))));
        var definition = FoundgineTemporalPlanMapper.map(compiled, "customer360", "1", grounded,
                step -> new FoundgineTemporalOperationBinding("execute-" + step.id(), "undo-" + step.id(),
                        false, null, "integration-" + step.domain()));

        assertEquals("customer360", definition.name());
        assertEquals(List.of("customer", "balance"), definition.steps().stream().map(x -> x.name()).toList());
        assertEquals(List.of("customer"), definition.steps().get(1).grounding().dependsOn());
        assertEquals(List.of("balance:read"), definition.steps().get(1).grounding().requiredClaims());
        assertEquals("finance", definition.steps().get(1).grounding().domain());
        assertEquals("customerId", definition.federation().identityAnchors().stream()
                .filter(x -> x.domain().equals("crm")).findFirst().orElseThrow().property());
        assertEquals(2, definition.expectedDomainMetadata().size());
    }

    @Test
    void stitchesCapabilityRowsUsingYamlIdentityAnchorsAndOutputProjection() {
        var compiled = compiledPlan();
        var grounded = new IntentComposition.Plan("source-fingerprint", List.of(
                new IntentComposition.MetadataSnapshot("crm", "v1", "a".repeat(64)),
                new IntentComposition.MetadataSnapshot("finance", "v2", "b".repeat(64))),
                List.of(
                    new IntentComposition.Step("customer", "crm", "subworkflow", "customer", "1",
                            "customer-service", List.of(), List.of("crm.customer"), List.of(), null, null, "a".repeat(64)),
                    new IntentComposition.Step("balance", "finance", "subworkflow", "balance", "2",
                            null, List.of("customer"), List.of("finance.balance"), List.of(), null, null, "b".repeat(64))));
        var definition = FoundgineTemporalPlanMapper.map(compiled, "customer360", "1", grounded,
                step -> new FoundgineTemporalOperationBinding("execute-" + step.id()));
        var outputs = Map.of(
                "customer", "{\"domain\":\"crm\",\"capability\":\"customer\",\"metadataFingerprint\":\""
                        + "a".repeat(64) + "\",\"identityProperty\":\"customerId\",\"rows\":[{\"customerId\":\"c-1\",\"name\":\"Ada\"}]}",
                "balance", "{\"domain\":\"finance\",\"capability\":\"balance\",\"metadataFingerprint\":\""
                        + "b".repeat(64) + "\",\"identityProperty\":\"accountCustomerId\",\"rows\":[{\"accountCustomerId\":\"c-1\",\"amount\":42}]}");
        var stitched = FoundgineFederatedOutputStitcher.stitch(definition, outputs);
        assertTrue(stitched.contains("\"customerId\":\"c-1\""));
        assertTrue(stitched.contains("\"customerName\":\"Ada\""));
        assertTrue(stitched.contains("\"balance\":42"));
    }

    private static FoundgineYamlFederationPlan compiledPlan() {
        return new FoundgineYamlFederationPlan("compiled-fingerprint",
                List.of(new FoundgineYamlFederationPlan.Domain("crm", List.of(new FoundgineYamlFederationPlan.ModelReference("Customer", "1"))),
                        new FoundgineYamlFederationPlan.Domain("finance", List.of(new FoundgineYamlFederationPlan.ModelReference("Balance", "2")))),
                List.of(new FoundgineYamlFederationPlan.FederatedIdentity("customer", "Customer", "crm", List.of(
                        new FoundgineYamlFederationPlan.IdentityAnchor("crm", "Customer", "1", "customerId"),
                        new FoundgineYamlFederationPlan.IdentityAnchor("finance", "Balance", "2", "accountCustomerId")))),
                List.of(),
                List.of(new FoundgineYamlFederationPlan.FederatedWorkflow("customer360", "1", "customer360",
                        "Customer 360", "customer", "crm", "customer", List.of("crm", "finance"),
                        "sequential", "intersect", 8, "customer360Result", List.of(
                                new FoundgineYamlFederationPlan.OutputField("customerId", "identity"),
                                new FoundgineYamlFederationPlan.OutputField("customerName", "crm.customer.name"),
                                new FoundgineYamlFederationPlan.OutputField("balance", "finance.balance.amount")))));
    }
}
