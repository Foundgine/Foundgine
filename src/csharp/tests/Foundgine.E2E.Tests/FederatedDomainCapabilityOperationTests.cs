// using Foundgine.Extensions.Temporal.Activities;
// using Foundgine.Extensions.Temporal.Contracts;
// using Foundgine.Federation;
// using Foundgine.Federation.Temporal;
// using Foundgine.Workflow;
// using Xunit;
//
// namespace Foundgine.E2E.Tests;
//
// public sealed class FederatedDomainCapabilityOperationTests
// {
//     [Fact]
//     public async Task Executes_grounded_capability_using_dependency_identity_and_domain_scoped_credential()
//     {
//         var endpoint = new RecordingEndpoint("finance", "FindOverdueInvoices", "fingerprint-finance",
//             [new DomainRow("C-100", [KeyValuePair.Create<string, object?>("OverdueBalance", "125.00")])]);
//         var credentials = new RecordingCredentials("finance-token");
//         var operation = new FederatedDomainCapabilityOperation(
//             new FederationDomainEndpointCatalog([endpoint]), credentials);
//         var federation = new FoundgineFederatedWorkflowContext(
//             "customer-health", "1", "identify_customer_health", "customer health", "Customer", "crm",
//             "ListCustomers", ["crm", "finance"], "derived", "intersect", 8, "CustomerHealth", [],
//             [new("crm", "Customer", "v1", "CustomerNumber"),
//              new("finance", "BillingAccount", "v1", "CustomerNumber")]);
//         var prior = JsonSerializer.Serialize(new
//         {
//             domain = "crm", capability = "ListCustomers", metadataFingerprint = "fingerprint-crm",
//             identityProperty = "CustomerNumber", rows = new[] { new { CustomerNumber = "C-100" }, new { CustomerNumber = "C-200" } }
//         });
//         var context = new FoundgineOperationContext("tenant-a", "workflow-user", null,
//             $"{\"asOf\":\"2026-12-11\"}", new Dictionary<string, string?> { ["subject"] = prior },
//             "wf/activity", 0, null, new FoundgineGroundedStepContext("finance", "subworkflow",
//                 "FindOverdueInvoicesWorkflow", "v1", null, ["subject"], ["finance.FindOverdueInvoices"], ["finance.read"], "fingerprint-finance"), federation);
//
//         var result = await operation.ExecuteAsync(context, CancellationToken.None);
//         Assert.Equal(new[] { "C-100" }, endpoint.Identities);
//         Assert.Equal("finance-token", endpoint.BearerToken);
//         Assert.Equal("tenant-a", credentials.TenantId);
//         using var output = JsonDocument.Parse(result.OutputJson!);
//         var envelope = Assert.Single(output.RootElement.EnumerateArray());
//         Assert.Equal("finance", envelope.GetProperty("domain").GetString());
//         Assert.Equal("FindOverdueInvoices", envelope.GetProperty("capability").GetString());
//         Assert.Equal("CustomerNumber", envelope.GetProperty("identityProperty").GetString());
//         Assert.Equal("C-100", envelope.GetProperty("rows")[0].GetProperty("CustomerNumber").GetString());
//         Assert.Equal("125.00", envelope.GetProperty("rows")[0].GetProperty("OverdueBalance").GetString());
//     }
//
//     [Fact]
//     public void Binding_resolver_maps_yaml_grounded_subworkflow_capability_not_subworkflow_name()
//     {
//         var resolver = new FederatedDomainCapabilityBindingResolver(
//             [("finance", "FindOverdueInvoices", "v1"), ("crm", "ListCustomers", "v1")]);
//         var step = new WorkflowIntentComposer.Step("overdue", "finance", "subworkflow",
//             "FindOverdueInvoicesWorkflow", "v1", "FindOverdueInvoices", ["subject"],
//             ["finance.FindOverdueInvoices"], ["finance.read"], null, null, "fingerprint-finance");
//         var binding = resolver.Resolve(step);
//         Assert.Equal(FederatedDomainCapabilityOperation.OperationName, binding.Operation);
//     }
//
//     [Fact]
//     public async Task Rejects_dependency_with_unexpected_identity_anchor()
//     {
//         var operation = new FederatedDomainCapabilityOperation(
//             new FederationDomainEndpointCatalog([new RecordingEndpoint("finance", "FindOverdueInvoices", "fp", [])]),
//             new RecordingCredentials("token"));
//         var federation = new FoundgineFederatedWorkflowContext("customer-health", "1", "intent", "description",
//             "Customer", "crm", "ListCustomers", ["crm", "finance"], "derived", "intersect", 8,
//             "CustomerHealth", [], [new("crm", "Customer", "v1", "CustomerNumber"),
//                 new("finance", "BillingAccount", "v1", "CustomerNumber")]);
//         var prior = "{\"domain\":\"crm\",\"capability\":\"ListCustomers\",\"metadataFingerprint\":\"fp\",\"identityProperty\":\"WrongKey\",\"rows\":[]}";
//         var context = new FoundgineOperationContext("tenant", "user", null, "{\"asOf\":\"2026-12-11\"}",
//             new Dictionary<string, string?> { ["subject"] = prior }, "key", null, 0, null,
//             new FoundgineGroundedStepContext("finance", "subworkflow", "FindOverdueInvoicesWorkflow", "v1",
//                 null, ["subject"], ["finance.FindOverdueInvoices"], [], "fp"), federation);
//         await Assert.ThrowsAsync<FoundgineNonRetryableOperationException>(() => operation.ExecuteAsync(context, CancellationToken.None));
//     }
//
//     private sealed class RecordingEndpoint(string domain, string capability, string fingerprint,
//         IReadOnlyList<DomainRow> rows) : IDomainEndpoint
//     {
//         public IReadOnlyList<string>? Identities { get; private set; }
//         public string? BearerToken { get; private set; }
//         public string Domain => domain;
//         public DomainMetadata Metadata() => new(domain, "v1", fingerprint, [], new Dictionary<string, IReadOnlyList<string>>());
//         public DomainResponse Execute(string requestedCapability, IReadOnlyList<string>? identities, string asOf, string? bearerToken)
//         {
//             Assert.Equal(capability, requestedCapability);
//             Assert.Equal("2026-12-11", asOf);
//             Identities = identities;
//             BearerToken = bearerToken;
//             return new(domain, capability, fingerprint, rows.Where(row => identities is null || identities.Contains(row.Identity)).ToArray());
//         }
//     }
//
//     private sealed class RecordingCredentials(string token) : IFederationDomainCredentialProvider
//     {
//         public string? TenantId { get; private set; }
//         public ValueTask<string> GetBearerTokenAsync(string domain, string tenantId, string initiator, CancellationToken cancellationToken = default)
//         {
//             Assert.Equal("finance", domain);
//             TenantId = tenantId;
//             return ValueTask.FromResult(token);
//         }
//     }
// }
