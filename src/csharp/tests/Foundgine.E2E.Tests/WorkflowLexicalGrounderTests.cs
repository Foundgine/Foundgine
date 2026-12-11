using Xunit;
using Foundgine.Workflow;

namespace Foundgine.E2E.Tests;

public sealed class WorkflowLexicalGrounderTests
{
    private static IntentDomainMetadata Domain() => new(
        "foundgine.intent-domain-metadata.v1", "ERP", "1.0.0", new string('a', 64),
        [], [],
        [new IntentServiceMetadata("supplier-risk-review", "1.0.0",
            "Review supplier compliance and fulfilment risk.",
            [new IntentAlias("supplier risk", 1.0, 100)],
            ["Assess supplier risk across certifications and incidents."], ["query"],
            new IntentEvidenceReference("supplier-request", "1.0.0"),
            new IntentEvidenceReference("supplier-result", "1.0.0"),
            new IntentServiceImplementation("workflow", "supplier-risk-review"), ["supplychain.read"])],
        [new IntentEvidenceMetadata("supplier-result", "1.0.0", "Supplier result.", [])],
        [new IntentSubworkflowMetadata("supplier-risk-review", "1.0.0",
            "Supplier risk assessment across domains.",
            [new IntentAlias("supplier risk assessment", 1.0, 100)],
            ["Review supplier risk."], [], ["query"], ["supplier-risk-review"], ["supplychain.read"]) ]);

    [Fact]
    public void WeightedAliasGroundsTheBusinessService()
    {
        var result = WorkflowLexicalGrounder.Ground(["supplier risk"], [Domain()]);
        var requirement = Assert.Single(result.Requirements);
        Assert.Equal("candidate", requirement.Status);
        Assert.Equal("supplier-risk-review", requirement.Candidates[0].Name);
        Assert.Contains("alias", requirement.Candidates[0].Evidence.Keys);
    }

    [Fact]
    public void CloseCandidatesAreReportedAsAmbiguous()
    {
        var domain = Domain();
        var result = WorkflowLexicalGrounder.Ground(["supplier risk"], [domain], minimumMargin: 0.20);
        Assert.Equal("ambiguous", Assert.Single(result.Requirements).Status);
    }

    [Fact]
    public void UnmatchedIntentIsNotBestEffortDispatched()
    {
        var result = WorkflowLexicalGrounder.Ground(["teleport moonbase"], [Domain()]);
        Assert.Equal("unmatched", Assert.Single(result.Requirements).Status);
        Assert.False(result.Complete);
    }

    [Fact]
    public void ActivityEnvelopeRejectsUnknownContractVersions()
    {
        var domain = Domain();
        var envelope = ActivityMetadataEnvelopeFactory.Create("erp-orders", domain,
            [], [new IntentContractReference("supplier-risk-review", "1.0.0")], [], new { status = "created" },
            new IntentContractReference("supplier-result", "1.0.0"));
        Assert.Equal(domain.Fingerprint, envelope.DomainMetadata.Fingerprint);
        Assert.Throws<ArgumentException>(() => ActivityMetadataEnvelopeFactory.Create("erp-orders", domain,
            [], [new IntentContractReference("unknown", "1.0.0")], [], new { status = "created" }));
        Assert.Throws<ArgumentException>(() => ActivityMetadataEnvelopeFactory.Create("erp-orders", domain,
            [], [], [], new { status = "created" }, new IntentContractReference("unknown", "1.0.0")));
    }

    [Fact]
    public void CrossDomainRequirementsCompileIntoPinnedDependencyPlan()
    {
        var erp = new IntentDomainMetadata("foundgine.intent-domain-metadata.v1", "ERP", "1.0.0", new string('a', 64), [], [],
            [new IntentServiceMetadata("create-sales-order", "2.0.0", "Create a customer sales order.",
                [new IntentAlias("create sales order", 1.0, 100)], ["Create a sales order"], ["sales-order.create"],
                new IntentEvidenceReference("sales-order-request", "1.0.0"), new IntentEvidenceReference("sales-order-result", "1.0.0"),
                new IntentServiceImplementation("host", null), ["sales-order.write"])], [],
            [new IntentSubworkflowMetadata("create-sales-order-workflow", "1.0.0", "Create and reserve a sales order.",
                [new IntentAlias("create sales order", 1.0, 100)], ["Create a sales order"], [], ["sales-order.create"],
                ["create-sales-order"], ["sales-order.write"]) ]);
        var crm = new IntentDomainMetadata("foundgine.intent-domain-metadata.v1", "CRM", "1.0.0", new string('b', 64), [], [],
            [new IntentServiceMetadata("notify-customer", "1.0.0", "Notify the customer about an order.",
                [new IntentAlias("notify customer", 1.0, 100)], ["Send customer order notification"], ["customer.notify"],
                new IntentEvidenceReference("notification-request", "1.0.0"), new IntentEvidenceReference("notification-result", "1.0.0"),
                new IntentServiceImplementation("host", null), ["customer.notify"])], [],
            [new IntentSubworkflowMetadata("notify-customer-workflow", "1.0.0", "Notify a customer about an order.",
                [new IntentAlias("notify customer", 1.0, 100)], ["Send customer order notification"], [], ["customer.notify"],
                ["notify-customer"], ["customer.notify"]) ]);
        const string intent = "Create sales order; notify customer";
        var proposal = new WorkflowIntentComposer.Proposal(intent,
        [
            new WorkflowIntentComposer.Requirement("create-order", "Create sales order", 0, 18, []),
            new WorkflowIntentComposer.Requirement("notify", "notify customer", 20, 35, ["create-order"])
        ]);
        var result = WorkflowIntentComposer.Compose(proposal, [crm, erp]);
        Assert.True(result.Executable, result.Message);
        Assert.Equal(new[] { "create-order", "notify" }, result.Plan!.Steps.Select(x => x.Id));
        Assert.Equal(new[] { "ERP", "CRM" }, result.Plan.Steps.Select(x => x.Domain));
        Assert.All(result.Plan.Steps, x => Assert.Equal("subworkflow", x.Kind));
        Assert.Equal("create-sales-order-workflow", result.Plan.Steps[0].Capability);
        Assert.Equal("create-sales-order", result.Plan.Steps[0].BusinessService);
        Assert.Equal("create-order", Assert.Single(result.Plan.Steps[1].DependsOn));
        Assert.Equal(new string('a', 64), result.Plan.Steps[0].MetadataFingerprint);
        Assert.Equal(2, result.Plan.Metadata.Count);
    }

    [Fact]
    public void RequirementProposalCannotInventTextOrReferenceUnknownDependencies()
    {
        const string intent = "Create sales order";
        Assert.Throws<ArgumentException>(() => WorkflowIntentComposer.Validate(new WorkflowIntentComposer.Proposal(intent,
            [new WorkflowIntentComposer.Requirement("create-order", "Delete sales order", 0, 18, [])])));
        Assert.Throws<ArgumentException>(() => WorkflowIntentComposer.Validate(new WorkflowIntentComposer.Proposal(intent,
            [new WorkflowIntentComposer.Requirement("create-order", intent, 0, intent.Length, ["missing"]) ])));
    }

    [Fact]
    public void RequirementDependencyCyclesAreRejected()
    {
        const string intent = "Create order; notify customer";
        Assert.Throws<ArgumentException>(() => WorkflowIntentComposer.Validate(new WorkflowIntentComposer.Proposal(intent,
        [
            new WorkflowIntentComposer.Requirement("create", "Create order", 0, 12, ["notify"]),
            new WorkflowIntentComposer.Requirement("notify", "notify customer", 14, 29, ["create"])
        ])));
    }

}
