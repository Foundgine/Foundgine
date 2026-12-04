using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Extensions.Keycloak.Configuration;
using Foundgine.Extensions.Keycloak.Warrants;
using Foundgine.SupplyChain.BenchmarkApi;
using Foundgine.SupplyChain.Domain;
using Microsoft.AspNetCore.Http;
using Xunit;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Security.Warrants;

namespace Foundgine.GraphQL.HotChocolate.Tests;

public sealed class SupplyChainWarrantAuthorizationTests
{
    [Fact]
    public void Customer_warrant_is_bound_to_its_issued_tenant()
    {
        using var keys = PemWarrantSigningKeyProvider.CreateEphemeral("test-key");
        var options = new FoundgineKeycloakOptions();
        options.RoleGrants["sc-customer"] =
        [
            new FoundgineKeycloakGrant { Capability = "SalesOrder.read", Operation = "read" }
        ];
        var context = new FoundgineKeycloakWarrantIssuer(options, keys)
            .Issue("alice", "tenant-a", ["sc-customer"]);

        Assert.NotNull(context);
        Assert.True(SecurityWarrantAuthorization.Allows(
            context.Warrant, context.Subject, context.Audience, "SalesOrder.read", "read",
            "tenant-a", "tenant-a"));
        Assert.False(SecurityWarrantAuthorization.Allows(
            context.Warrant, context.Subject, context.Audience, "SalesOrder.read", "read",
            "tenant-b", "tenant-b"));
    }

    [Fact]
    public void Analyst_warrant_does_not_inherit_customer_or_operator_capabilities()
    {
        using var keys = PemWarrantSigningKeyProvider.CreateEphemeral("test-key");
        var options = new FoundgineKeycloakOptions();
        options.RoleGrants["sc-analyst"] =
        [
            new FoundgineKeycloakGrant { Capability = "Supplier.read", Operation = "read" }
        ];
        var context = new FoundgineKeycloakWarrantIssuer(options, keys)
            .Issue("analyst", "tenant-a", ["sc-analyst"]);

        Assert.NotNull(context);
        Assert.True(SecurityWarrantAuthorization.Allows(
            context.Warrant, context.Subject, context.Audience, "Supplier.read", "read",
            "tenant-a", "tenant-a"));
        Assert.False(SecurityWarrantAuthorization.Allows(
            context.Warrant, context.Subject, context.Audience, "Shipment.update", "update",
            "tenant-a", "tenant-a"));
    }

    private static ISemanticAuthorizationPolicy PolicyFor(params Claim[] claims)
    {
        var principal = new ClaimsPrincipal(new ClaimsIdentity(claims, "test"));
        return new SupplyChainBenchmarkModel().BuildAuthorization().CreatePolicy(() => principal);
    }

    private static bool IsOwnerComparison(AuthorizationPredicate? p) =>
        p is { Kind: AuthorizationPredicateKind.Equal } &&
        new[] { p.Left, p.Right }.Any(x => x is { Kind: AuthorizationPredicateKind.MemberAccess, Name: "CustomerId" } &&
                                           x.Left?.Kind == AuthorizationPredicateKind.ResourceParameter) &&
        new[] { p.Left, p.Right }.Any(x => x is { Kind: AuthorizationPredicateKind.MemberAccess, Name: "CustomerId" } &&
                                           x.Left?.Kind == AuthorizationPredicateKind.ContextParameter);

    [Fact]
    public void Customer_sales_order_read_uses_a_bound_owner_predicate()
    {
        var policy = PolicyFor(new Claim(ClaimTypes.Role, "sc-customer"), new Claim("customer_id", "42"));

        var predicate = policy.GetPredicate(SupplyChainSemantics.SalesOrder.Entity, AuthorizationOperation.Read);

        Assert.True(IsOwnerComparison(predicate));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("abc")]
    [InlineData("4.5")]
    public void Customer_without_a_valid_customer_id_reads_no_rows(string? customerId)
    {
        var claims = new List<Claim> { new(ClaimTypes.Role, "sc-customer") };
        if (customerId is not null) claims.Add(new Claim("customer_id", customerId));
        var policy = PolicyFor(claims.ToArray());

        var predicate = policy.GetPredicate(SupplyChainSemantics.SalesOrder.Entity, AuthorizationOperation.Read);

        Assert.NotNull(predicate);
        Assert.Equal(AuthorizationPredicateKind.Constant, predicate.Kind);
        Assert.Equal("false", predicate.Value);
    }

    [Fact]
    public void Operator_does_not_receive_customer_owner_predicate()
    {
        var policy = PolicyFor(new Claim(ClaimTypes.Role, "sc-operator"));

        Assert.Null(policy.GetPredicate(SupplyChainSemantics.SalesOrder.Entity, AuthorizationOperation.Read));
        Assert.True(policy.CanAccessEntity(SupplyChainSemantics.SalesOrder.Entity));
    }

    [Fact]
    public void Policy_is_deny_by_default_for_entities_a_role_does_not_grant()
    {
        var analyst = PolicyFor(new Claim(ClaimTypes.Role, "sc-analyst"));
        Assert.True(analyst.CanAccessEntity(SupplyChainSemantics.Supplier.Entity));
        Assert.False(analyst.CanAccessEntity(SupplyChainSemantics.SalesOrder.Entity));
        Assert.False(analyst.CanWriteEntity(SupplyChainSemantics.Shipment.Entity));

        var customer = PolicyFor(new Claim(ClaimTypes.Role, "sc-customer"), new Claim("customer_id", "1"));
        Assert.False(customer.CanAccessEntity(SupplyChainSemantics.Supplier.Entity));
        Assert.True(customer.CanWriteEntity(SupplyChainSemantics.SalesOrder.Entity));
        Assert.False(customer.CanWriteEntity(SupplyChainSemantics.Shipment.Entity));

        Assert.False(PolicyFor().CanAccessEntity(SupplyChainSemantics.CatalogProduct.Entity));
    }

    [Fact]
    public void Benchmark_model_builds_and_declares_the_keycloak_roles()
    {
        // BuildAuthorization throws on an invalid declaration (for example a Read that follows a Create on one entity).
        var authorization = new SupplyChainBenchmarkModel().BuildAuthorization();

        foreach (var role in new[] { "sc-customer", "sc-operator", "sc-analyst", "sc-manager" })
            Assert.Contains(role, authorization.Roles);

        var customer = PolicyFor(new Claim(ClaimTypes.Role, "sc-customer"), new Claim("customer_id", "1"));
        Assert.True(customer.CanAccessEntity(SupplyChainSemantics.SalesOrderLine.Entity));
        Assert.True(customer.CanWriteEntity(SupplyChainSemantics.SalesOrderLine.Entity));
    }
}
