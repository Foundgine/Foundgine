using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Workflow;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class TemporalPlanMapperTests
{
    private sealed class Resolver : IFoundgineTemporalPlanBindingResolver
    {
        public FoundgineTemporalOperationBinding Resolve(WorkflowIntentComposer.Step step) =>
            step.Domain == "ERP" && step.Capability == "create-order-workflow"
                ? new FoundgineTemporalOperationBinding("erp.create-order", "erp.compensate-order", Integration: "erp-orders")
                : throw new InvalidOperationException("No explicit operation binding.");
    }

    private static WorkflowIntentComposer.Plan Plan() => new("intent-fingerprint",
        [new WorkflowIntentComposer.MetadataSnapshot("ERP", "1.0.0", new string('a', 64))],
        [new WorkflowIntentComposer.Step("create-order", "ERP", "subworkflow", "create-order-workflow", "2.0.0",
            "create-order", [], ["sales-order.write"], ["orders.write"], null, null, new string('a', 64))]);

    [Fact]
    public void MapsGroundedSubworkflowOnlyThroughExplicitHostBinding()
    {
        var definition = FoundgineTemporalPlanMapper.Map("order-process", Plan(), new Resolver());
        var step = Assert.Single(definition.Steps);
        Assert.Equal("erp.create-order", step.Operation);
        Assert.Equal("erp.compensate-order", step.CompensationOperation);
        Assert.Equal("erp-orders", step.Integration);
        Assert.Equal("ERP", step.Grounding!.Domain);
        Assert.Equal("create-order-workflow", step.Grounding.Capability);
        Assert.Equal("create-order", step.Grounding.BusinessService);
        Assert.Equal("orders.write", Assert.Single(step.Grounding.RequiredClaims));
        Assert.Equal(new string('a', 64), Assert.Single(definition.ExpectedDomainMetadata!).Fingerprint);
    }

    [Fact]
    public void RejectsUnmappedSubworkflowInsteadOfGuessingOperationName()
    {
        var resolver = new Resolver();
        var plan = Plan() with
        {
            Steps = [Plan().Steps[0] with { Capability = "unmapped-workflow" }]
        };
        Assert.Throws<InvalidOperationException>(() => FoundgineTemporalPlanMapper.Map("order-process", plan, resolver));
    }


    [Fact]
    public void RetainsCompiledFederationWorkflowAndOutputProjectionInTemporalInput()
    {
        var workflow = new FoundgineYamlFederatedWorkflow("customer-health", "v1", "identify_customer_health",
            "Identify a customer's health", "Customer", "ERP", "ListCustomers", ["ERP", "finance"],
            "derived", "intersect", 8, "CustomerHealth",
            [new FoundgineYamlFederatedOutputField("CustomerNumber", "identity"),
             new FoundgineYamlFederatedOutputField("OutstandingBalance", "finance.FindOutstandingBalances.OutstandingBalance")],
            [new FoundgineYamlFederatedIdentityAnchor("ERP", "Customer", "v1", "CustomerNumber"),
             new FoundgineYamlFederatedIdentityAnchor("finance", "BillingAccount", "v1", "CustomerNumber")]);
        var definition = FoundgineTemporalPlanMapper.Map("customer-health", Plan(), workflow, new Resolver());
        Assert.Equal("Customer", definition.Federation!.SubjectIdentity);
        Assert.Equal("CustomerHealth", definition.Federation.OutputEntity);
        Assert.Equal(2, definition.Federation.OutputFields.Count);
        Assert.Equal("finance.FindOutstandingBalances.OutstandingBalance", definition.Federation.OutputFields[1].From);
        Assert.Equal(2, definition.Federation.IdentityAnchors!.Count);
        Assert.Contains(definition.Federation.IdentityAnchors!, anchor => anchor.Domain == "finance" && anchor.Property == "CustomerNumber");
    }

    [Fact]
    public void RejectsGroundedStepsOutsideDeclaredFederationDomains()
    {
        var workflow = new FoundgineYamlFederatedWorkflow("customer-health", "v1", "identify_customer_health",
            "Identify a customer's health", "Customer", "ERP", "ListCustomers", ["ERP", "finance"],
            "derived", "intersect", 8, "CustomerHealth",
            [new FoundgineYamlFederatedOutputField("CustomerNumber", "identity")],
            [new FoundgineYamlFederatedIdentityAnchor("ERP", "Customer", "v1", "CustomerNumber"),
             new FoundgineYamlFederatedIdentityAnchor("finance", "BillingAccount", "v1", "CustomerNumber")]);
        var plan = Plan() with { Steps = [Plan().Steps[0] with { Domain = "CRM" }] };
        Assert.Throws<ArgumentException>(() => FoundgineTemporalPlanMapper.Map("customer-health", plan, workflow, new Resolver()));
    }

    [Fact]
    public void RejectsStepWhoseFingerprintDoesNotMatchPinnedDomainSnapshot()
    {
        var plan = Plan() with
        {
            Steps = [Plan().Steps[0] with { MetadataFingerprint = new string('b', 64) }]
        };
        Assert.Throws<ArgumentException>(() => FoundgineTemporalPlanMapper.Map("order-process", plan, new Resolver()));
    }

    [Fact]
    public void RejectsForwardDependenciesRatherThanSilentlyReorderingThePlan()
    {
        var first = Plan().Steps[0] with { DependsOn = ["later"] };
        var later = Plan().Steps[0] with { Id = "later", DependsOn = [] };
        var plan = Plan() with { Steps = [first, later] };
        Assert.Throws<ArgumentException>(() => FoundgineTemporalPlanMapper.Map("order-process", plan, new Resolver()));
    }
    [Fact]
    public void RegistersFederatedWorkflowTemplateWithoutStaticSteps()
    {
        var workflow = new FoundgineYamlFederatedWorkflow("customer-health", "v1", "identify_customer_health",
            "Identify a customer's health", "Customer", "crm", "ListCustomers", ["crm", "finance"],
            "derived", "intersect", 8, "CustomerHealth",
            [new FoundgineYamlFederatedOutputField("CustomerNumber", "identity")],
            [new FoundgineYamlFederatedIdentityAnchor("crm", "Customer", "v1", "CustomerNumber"),
             new FoundgineYamlFederatedIdentityAnchor("finance", "BillingAccount", "v1", "CustomerNumber")]);
        var catalog = new FoundgineProcessCatalog().AddFederatedWorkflow(workflow, new Resolver());

        Assert.Contains("customer-health", catalog.Names);
        Assert.True(catalog.TryGetFederated("customer-health", out var registration));
        Assert.Equal("v1", registration.Workflow.Version);
        Assert.False(catalog.TryGet("customer-health", out _));
        Assert.Throws<ArgumentException>(() => catalog.AddFederatedWorkflow(workflow, new Resolver()));
    }

}
