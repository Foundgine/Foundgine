using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Workflows;
using System.Text.Json;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class FederatedOutputStitcherTests
{
    private const string Fingerprint = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    [Fact]
    public void ProjectsRowsByYamlDeclaredIdentityAnchorsAndIntersectsDomains()
    {
        var definition = Definition();
        var outputs = new Dictionary<string, string?>
        {
            ["crm-customers"] = Envelope("crm", "ListCustomers", "CustomerNumber",
                """[{"CustomerNumber":"C-1","Name":"Ada"},{"CustomerNumber":"C-2","Name":"Grace"}]"""),
            ["finance-overdue"] = Envelope("finance", "FindOverdueInvoices", "CustomerNumber",
                """[{"CustomerNumber":"C-1","OverdueBalance":125.50},{"CustomerNumber":"C-3","OverdueBalance":80}]"""),
            ["support-open"] = Envelope("support", "FindOpenTickets", "AccountNumber",
                """[{"AccountNumber":"C-1","OpenTicketCount":2},{"AccountNumber":"C-2","OpenTicketCount":1}]""")
        };

        var json = FoundgineFederatedOutputStitcher.Stitch(definition, outputs);

        using var document = JsonDocument.Parse(json);
        var row = Assert.Single(document.RootElement.EnumerateArray());
        Assert.Equal("C-1", row.GetProperty("CustomerNumber").GetString());
        Assert.Equal("Ada", row.GetProperty("Name").GetString());
        Assert.Equal(125.50m, row.GetProperty("OverdueBalance").GetDecimal());
        Assert.Equal(2, row.GetProperty("OpenTicketCount").GetInt32());
    }


    [Fact]
    public void Stitches_multiple_capability_outputs_from_one_grounded_subworkflow()
    {
        var step = new FoundgineProcessStep("finance-review", "operation.finance-review", Grounding:
            new FoundgineGroundedStepContext("finance", "subworkflow", "customer-financial-review", "v1",
                null, [], ["finance.FindOutstandingBalances", "finance.FindOverdueInvoices"], [], Fingerprint));
        var federation = new FoundgineFederatedWorkflowContext("customer-health", "v1", "identify_customer_health",
            "Customer health", "Customer", "crm", "ListCustomers", ["crm", "finance"],
            "derived", "intersect", 8, "CustomerHealth",
            [new("CustomerNumber", "identity"), new("OutstandingBalance", "finance.FindOutstandingBalances.OutstandingBalance"),
             new("OverdueBalance", "finance.FindOverdueInvoices.OverdueBalance")],
            [new("crm", "Customer", "v1", "CustomerNumber"), new("finance", "BillingAccount", "v1", "CustomerNumber")]);
        var definition = new FoundgineProcessDefinition("customer-health", [step], Federation: federation);
        var outputs = new Dictionary<string, string?>
        {
            ["finance-review"] = $$"""
               [
                   {"domain":"finance","capability":"FindOutstandingBalances","metadataFingerprint":"{{Fingerprint}}","identityProperty":"CustomerNumber","rows":[{"CustomerNumber":"C-1","OutstandingBalance":200}]},
                   {"domain":"finance","capability":"FindOverdueInvoices","metadataFingerprint":"{{Fingerprint}}","identityProperty":"CustomerNumber","rows":[{"CustomerNumber":"C-1","OverdueBalance":125}]}
               ]
               """
         };
         var json = FoundgineFederatedOutputStitcher.Stitch(definition, outputs);
         using var document = JsonDocument.Parse(json);
         var row = Assert.Single(document.RootElement.EnumerateArray());
         Assert.Equal(200, row.GetProperty("OutstandingBalance").GetInt32());
         Assert.Equal(125, row.GetProperty("OverdueBalance").GetInt32());
         }

         [Fact]
         public void RejectsResultUsingIdentityPropertyDifferentFromYamlAnchor()
         {
         var definition = Definition();
         var outputs = new Dictionary<string, string?>
         {
         ["crm-customers"] = Envelope("crm", "ListCustomers", "Id",
         """[{"Id":"C-1","Name":"Ada"}]"""),
            ["finance-overdue"] = Envelope("finance", "FindOverdueInvoices", "CustomerNumber", "[]"),
            ["support-open"] = Envelope("support", "FindOpenTickets", "AccountNumber", "[]")
        };

        Assert.Throws<InvalidOperationException>(() => FoundgineFederatedOutputStitcher.Stitch(definition, outputs));
    }

    private static FoundgineProcessDefinition Definition()
    {
        var steps = new[]
        {
            Step("crm-customers", "crm", "ListCustomers"),
            Step("finance-overdue", "finance", "FindOverdueInvoices"),
            Step("support-open", "support", "FindOpenTickets")
        };
        var federation = new FoundgineFederatedWorkflowContext("customer-health", "v1", "identify_customer_health",
            "Customer health", "Customer", "crm", "ListCustomers", ["crm", "finance", "support"],
            "derived", "intersect", 8, "CustomerHealth",
            [new("CustomerNumber", "identity"), new("Name", "crm.ListCustomers.Name"),
             new("OverdueBalance", "finance.FindOverdueInvoices.OverdueBalance"),
             new("OpenTicketCount", "support.FindOpenTickets.OpenTicketCount")],
            [new("crm", "Customer", "v1", "CustomerNumber"),
             new("finance", "BillingAccount", "v1", "CustomerNumber"),
             new("support", "Requester", "v1", "AccountNumber")]);
        return new FoundgineProcessDefinition("customer-health", steps, Federation: federation);
    }

    private static FoundgineProcessStep Step(string id, string domain, string capability) =>
        new(id, "operation." + capability, Grounding: new FoundgineGroundedStepContext(
            domain, "subworkflow", capability, "v1", null, [], [], [], Fingerprint));

    private static string Envelope(string domain, string capability, string identityProperty, string rows) =>
        $$"""{"domain":"{{domain}}","capability":"{{capability}}","metadataFingerprint":"{{Fingerprint}}","identityProperty":"{{identityProperty}}","rows":{{rows}}}""";
}
