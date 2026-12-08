using Crm.Api.Application;
using Crm.Api.Application.Querying;
using Crm.Api.Domain;
using Xunit;

// Pure: compiles the CRM's fluent authorization and checks the open-intent boundary derived from it.
public class CrmAuthorizationConfigurationTests
{
    private static readonly string[] Audit = ["CreatedBy", "UpdatedBy", "SubmittedBy", "DecidedBy"];

    [Fact]
    public void The_orchestrator_role_reads_exactly_the_open_intent_entities()
    {
        var readable = CrmOpenIntentBoundary.Authorization.DescribeRole(CrmRoles.Orchestrator)
            .ReadableEntities.Select(e => e.Entity).Order(StringComparer.Ordinal).ToArray();
        Assert.Equal(["Contact", "Customer", "Opportunity", "Quote", "QuoteLine"], readable);
        Assert.Equal(readable, CrmIntentSpec.Allowed.Keys.Order(StringComparer.Ordinal).ToArray());
    }

    [Theory]
    [InlineData("CustomerIntegrationMapping")]
    [InlineData("ReturnRequest")]
    [InlineData("ReturnRequestLine")]
    public void Entities_without_a_grant_are_not_readable(string entity) =>
        Assert.DoesNotContain(entity, CrmIntentSpec.Allowed.Keys);

    [Fact]
    public void Audit_members_are_never_readable()
    {
        foreach (var (entity, fields) in CrmIntentSpec.Allowed)
            foreach (var audit in Audit)
                Assert.DoesNotContain(audit, fields);
    }

    [Fact]
    public void Business_fields_stay_readable_and_the_tenant_is_selectable()
    {
        Assert.Superset(new HashSet<string> { "Id", "TenantId", "Name", "Email", "Phone", "Status", "Kind", "CreatedAt", "UpdatedAt" },
            (HashSet<string>)CrmIntentSpec.Allowed["Customer"]);
        Assert.Superset(new HashSet<string> { "Id", "TenantId", "QuoteId", "Sku", "Quantity", "UnitPrice" },
            (HashSet<string>)CrmIntentSpec.Allowed["QuoteLine"]);
        Assert.Contains("ErpOrderId", CrmIntentSpec.Allowed["Quote"]);
    }

    [Fact]
    public void The_orchestrator_role_cannot_write()
    {
        var role = CrmOpenIntentBoundary.Authorization.DescribeRole(CrmRoles.Orchestrator);
        Assert.Empty(role.WritableEntities);
    }

    [Fact]
    public void The_tenant_comes_from_the_trusted_actor_claim() =>
        Assert.Contains(CrmOpenIntentBoundary.Authorization.Claims, c => c.ClaimName == "tenant_id");
}

// The Temporal integration has its own policy, built from the same fluent model and independent of the host policy.
public class CrmIntegrationPoliciesTests
{
    private static Foundgine.Core.Abstractions.EntityId E(string n) => Foundgine.Core.Abstractions.EntityId.Create(n);
    private static Foundgine.Core.Abstractions.FieldId F(string e, string m) => Foundgine.Core.Abstractions.FieldId.Create(e, m);

    [Fact]
    public void The_temporal_policy_reads_granted_entities_and_fields_only()
    {
        var policy = CrmIntegrationPolicies.Temporal("acme").Policy;
        Assert.True(policy.CanAccessEntity(E("Customer")));
        Assert.True(policy.CanAccessField(E("Customer"), F("Customer", "Name")));
        Assert.False(policy.CanAccessField(E("Customer"), F("Customer", "CreatedBy")));
        Assert.False(policy.CanAccessEntity(E("ReturnRequest")));
        Assert.False(policy.CanWriteEntity(E("Customer")));
    }

    [Fact]
    public void The_temporal_policy_needs_a_tenant()
    {
        Assert.Throws<UnauthorizedAccessException>(() => CrmIntegrationPolicies.Temporal(""));
        Assert.Throws<UnauthorizedAccessException>(() => CrmIntegrationPolicies.Temporal("  "));
    }
}
