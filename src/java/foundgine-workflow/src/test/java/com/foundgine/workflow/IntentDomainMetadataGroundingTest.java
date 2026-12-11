package com.foundgine.workflow;

import java.util.List;
import java.util.Map;

/** Dependency-free executable regression checks: java ...IntentDomainMetadataGroundingTest. */
public final class IntentDomainMetadataGroundingTest {
    public static void main(String[] args) {
        var service = new IntentDomainMetadata.Service("supplier-risk-review", "1.0.0",
                "Review supplier compliance and fulfilment risk.",
                List.of(new IntentDomainMetadata.Alias("supplier risk", 0.8, 80)),
                List.of("Assess supplier risk across certifications and incidents."), List.of("query"),
                new IntentDomainMetadata.EvidenceReference("supplier-request", "1.0.0"),
                new IntentDomainMetadata.EvidenceReference("supplier-result", "1.0.0"),
                new IntentDomainMetadata.ServiceImplementation("workflow", "supplier-risk-review"), List.of("supplychain.read"));
        var domain = new IntentDomainMetadata.Document(IntentDomainMetadata.SCHEMA, "ERP", "1.0.0", "a".repeat(64),
                List.of(), List.of(), List.of(service), List.of(new IntentDomainMetadata.Evidence("supplier-result", "1.0.0", "Supplier result.", List.of())), List.of());
        var result = IntentDomainMetadata.ground(List.of("supplier risk"), List.of(domain));
        var selected = result.requirements().getFirst();
        if (!selected.status().equals("candidate")) throw new AssertionError("Expected a grounded candidate: " + selected);
        if (!selected.candidates().getFirst().name().equals("supplier-risk-review"))
            throw new AssertionError("Unexpected candidate: " + selected.candidates());
        var envelope = IntentDomainMetadata.activityEnvelope("erp-orders", domain,
                List.of(), List.of(new IntentDomainMetadata.ContractReference("supplier-risk-review", "1.0.0")),
                List.of(), Map.of("status", "created"), new IntentDomainMetadata.ContractReference("supplier-result", "1.0.0"));
        if (!envelope.domainMetadata().fingerprint().equals(domain.fingerprint()))
            throw new AssertionError("Activity did not return its metadata fingerprint");
        try {
            IntentDomainMetadata.activityEnvelope("erp-orders", domain, List.of(),
                    List.of(new IntentDomainMetadata.ContractReference("unknown", "1.0.0")), List.of(), Map.of(), null);
            throw new AssertionError("Unknown service contract should be rejected");
        } catch (IllegalArgumentException expected) { /* expected */ }
        try {
            IntentDomainMetadata.activityEnvelope("erp-orders", domain, List.of(), List.of(), List.of(), Map.of(),
                    new IntentDomainMetadata.ContractReference("unknown", "1.0.0"));
            throw new AssertionError("Unknown Evidence contract should be rejected");
        } catch (IllegalArgumentException expected) { /* expected */ }
        var unmatched = IntentDomainMetadata.ground(List.of("teleport moonbase"), List.of(domain));
        if (!unmatched.requirements().getFirst().status().equals("unmatched"))
            throw new AssertionError("Unexpected unmatched status: " + unmatched);
        var erpService = new IntentDomainMetadata.Service("create-sales-order", "2.0.0",
                "Create a customer sales order.", List.of(new IntentDomainMetadata.Alias("create sales order", 1.0, 100)),
                List.of("Create a sales order"), List.of("sales-order.create"),
                new IntentDomainMetadata.EvidenceReference("sales-order-request", "1.0.0"),
                new IntentDomainMetadata.EvidenceReference("sales-order-result", "1.0.0"),
                new IntentDomainMetadata.ServiceImplementation("host", null), List.of("sales-order.write"));
        var crmService = new IntentDomainMetadata.Service("notify-customer", "1.0.0",
                "Notify the customer about an order.", List.of(new IntentDomainMetadata.Alias("notify customer", 1.0, 100)),
                List.of("Send customer order notification"), List.of("customer.notify"),
                new IntentDomainMetadata.EvidenceReference("notification-request", "1.0.0"),
                new IntentDomainMetadata.EvidenceReference("notification-result", "1.0.0"),
                new IntentDomainMetadata.ServiceImplementation("host", null), List.of("customer.notify"));
        var erpSubworkflow = new IntentDomainMetadata.Subworkflow("create-sales-order-workflow", "1.0.0",
                "Create and reserve a sales order.", List.of(new IntentDomainMetadata.Alias("create sales order", 1.0, 100)),
                List.of("Create a sales order"), List.of(), List.of("sales-order.create"), List.of("create-sales-order"), List.of("sales-order.write"));
        var crmSubworkflow = new IntentDomainMetadata.Subworkflow("notify-customer-workflow", "1.0.0",
                "Notify a customer about an order.", List.of(new IntentDomainMetadata.Alias("notify customer", 1.0, 100)),
                List.of("Send customer order notification"), List.of(), List.of("customer.notify"), List.of("notify-customer"), List.of("customer.notify"));
        var erp = new IntentDomainMetadata.Document(IntentDomainMetadata.SCHEMA, "ERP", "1.0.0", "a".repeat(64),
                List.of(), List.of(), List.of(erpService), List.of(), List.of(erpSubworkflow));
        var crm = new IntentDomainMetadata.Document(IntentDomainMetadata.SCHEMA, "CRM", "1.0.0", "b".repeat(64),
                List.of(), List.of(), List.of(crmService), List.of(), List.of(crmSubworkflow));
        String original = "Create sales order; notify customer";
        var proposal = new IntentComposition.Proposal(original, List.of(
                new IntentComposition.Requirement("create-order", "Create sales order", 0, 18, List.of()),
                new IntentComposition.Requirement("notify", "notify customer", 20, 35, List.of("create-order"))));
        var composition = IntentComposition.compose(proposal, List.of(crm, erp), 0.20, 0.05);
        if (!composition.executable()) throw new AssertionError("Expected cross-domain plan: " + composition.message());
        if (!composition.plan().steps().stream().map(IntentComposition.Step::domain).toList().equals(List.of("ERP", "CRM")))
            throw new AssertionError("Unexpected cross-domain step order: " + composition.plan().steps());
        if (!composition.plan().steps().stream().allMatch(s -> s.kind().equals("subworkflow")))
            throw new AssertionError("Business services must resolve to semantic subworkflows");
        if (!"create-sales-order-workflow".equals(composition.plan().steps().getFirst().capability())
                || !"create-sales-order".equals(composition.plan().steps().getFirst().businessService()))
            throw new AssertionError("Service was not mapped to its published subworkflow");
        if (!composition.plan().steps().get(1).dependsOn().equals(List.of("create-order")))
            throw new AssertionError("Dependency was not preserved in the compiled plan");
        try {
            IntentComposition.validate(new IntentComposition.Proposal(original, List.of(
                    new IntentComposition.Requirement("create-order", "invented operation", 0, 18, List.of()))));
            throw new AssertionError("Interpreter must not invent source text");
        } catch (IllegalArgumentException expected) { /* expected */ }
        try {
            IntentComposition.validate(new IntentComposition.Proposal(original, List.of(
                    new IntentComposition.Requirement("create-order", "Create sales order", 0, 18, List.of("missing")))));
            throw new AssertionError("Unknown dependencies must be rejected");
        } catch (IllegalArgumentException expected) { /* expected */ }
        System.out.println("IntentDomainMetadataGroundingTest: passed");
    }
}
