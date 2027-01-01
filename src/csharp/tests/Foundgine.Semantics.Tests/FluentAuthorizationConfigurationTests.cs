using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class FluentAuthorizationConfigurationTests
{
    private sealed class Customer { public int Id { get; set; } }
    private sealed class Order { public int CustomerId { get; set; } }
    private sealed record Actor(int CustomerId);

    private sealed class ReadOnlyExportModel : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model)
        {
            model.Semantic<Customer>(entity => entity.ToEntity("Customer"));
            model.Authorization<Actor>(auth => auth.Role("reader").Read<Customer>());
        }
    }

    private sealed class ShopModel : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model)
        {
            model.Semantic<Customer>(entity => entity.ToEntity("Customer"));
            model.Semantic<Order>(entity => entity.ToEntity("Order"));
            model.Authorization<Actor>(auth =>
            {
                auth.Claim(actor => actor.CustomerId, "customer_id");
                auth.Role("customer")
                    .Read<Customer>((actor, customer) => actor.CustomerId == customer.Id)
                    .Capability<Customer>("Customer.Export")
                    .Read<Order>((actor, order) => actor.CustomerId == order.CustomerId);
                auth.Role("manager")
                    .Read<Customer>()
                    .Read<Order>();
            });
        }
    }

    private static ClaimsPrincipal Principal(params Claim[] claims) =>
        new(new ClaimsIdentity(claims, "test", "sub", "role"));

    [Fact]
    public void Fluent_declaration_projects_only_configured_claims_and_derives_root_roles()
    {
        var authorization = new ShopModel().BuildAuthorization();
        var customer = Principal(new Claim("role", "customer"), new Claim("customer_id", "42"));

        Assert.Equal(new[] { "customer", "manager" }, authorization.RootRoles("Customer").OrderBy(x => x).ToArray());
        Assert.Equal(new[] { "customer", "manager" }, authorization.RootRoles("Order").OrderBy(x => x).ToArray());
        Assert.Equal(42, authorization.CreateExecutionContext(customer).EffectiveValues["user.CustomerId"]);
        Assert.Null(authorization.MissingClaimError(customer));
    }

    [Fact]
    public void Conditional_read_policy_is_bound_to_the_authenticated_role()
    {
        var authorization = new ShopModel().BuildAuthorization();
        var customer = Principal(new Claim("role", "customer"), new Claim("customer_id", "42"));
        var policy = authorization.CreatePolicy(() => customer);

        Assert.True(policy.CanAccessEntity(EntityId.Create("Customer")));
        Assert.Equal(AuthorizationPredicateKind.Equal,
            policy.GetPredicate(EntityId.Create("Customer"), AuthorizationOperation.Read)!.Kind);
        Assert.False(policy.CanWriteEntity(EntityId.Create("Customer")));
    }

    [Fact]
    public void Named_capability_preserves_the_entity_row_predicate()
    {
        var authorization = new ShopModel().BuildAuthorization();
        var customer = Principal(new Claim("role", "customer"), new Claim("customer_id", "42"));
        var policy = authorization.CreatePolicy(() => customer);

        var decision = policy.GetEntityAccess(EntityId.Create("Customer"), AuthorizationOperation.Read,
            new AuthorizationOperationName("Customer.Export"));

        Assert.Equal(AuthorizationAccess.Conditional, decision.Access);
        Assert.Equal(AuthorizationPredicateKind.Equal, decision.Predicate!.Kind);
    }

    [Fact]
    public void Read_permission_does_not_grant_the_export_capability()
    {
        var authorization = new ReadOnlyExportModel().BuildAuthorization();
        var reader = Principal(new Claim("role", "reader"));
        var policy = authorization.CreatePolicy(() => reader);

        Assert.True(policy.CanAccessEntity(EntityId.Create("Customer")));
        // Export is only possible with a policy that declares it never infers named operations from read access.
        Assert.True(policy is Foundgine.Core.Semantic.Authorization.IExplicitNamedOperationPolicy);
        var export = policy.GetEntityAccess(EntityId.Create("Customer"), AuthorizationOperation.Read,
            new AuthorizationOperationName("Customer.Export"));
        Assert.Equal(AuthorizationAccess.Denied, export.Access);
    }

    [Fact]
    public void Missing_or_malformed_claim_is_reported_and_does_not_remove_row_predicate()
    {
        var authorization = new ShopModel().BuildAuthorization();
        var customer = Principal(new Claim("role", "customer"), new Claim("customer_id", "not-an-int"));
        var policy = authorization.CreatePolicy(() => customer);

        Assert.NotNull(authorization.MissingClaimError(customer));
        Assert.NotNull(policy.GetPredicate(EntityId.Create("Customer"), AuthorizationOperation.Read));
    }

    [Fact]
    public void Broad_role_does_not_erase_restrictive_role_predicate()
    {
        var authorization = new ShopModel().BuildAuthorization();
        var principal = Principal(
            new Claim("role", "customer"),
            new Claim("role", "manager"),
            new Claim("customer_id", "42"));
        var policy = authorization.CreatePolicy(() => principal);

        Assert.Equal(AuthorizationPredicateKind.Equal,
            policy.GetPredicate(EntityId.Create("Customer"), AuthorizationOperation.Read)!.Kind);
    }
}
