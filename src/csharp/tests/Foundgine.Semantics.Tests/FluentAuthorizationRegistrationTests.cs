using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Runtime.Authorization;
using Microsoft.Extensions.DependencyInjection;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class FluentAuthorizationRegistrationTests
{
    private sealed class Customer { public int Id { get; set; } public string Email { get; set; } = ""; }
    private sealed record Actor(int CustomerId);

    private sealed class Model : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model)
        {
            model.Semantic<Customer>(entity => entity.ToEntity("Customer"));
            model.Authorization<Actor>(auth =>
            {
                auth.Claim(a => a.CustomerId, "customer_id");
                auth.Role("customer").Read<Customer>((a, c) => a.CustomerId == c.Id);
                auth.Role("manager").Read<Customer>().Update<Customer>();
            });
        }
    }

    private static ClaimsPrincipal Principal(params string[] roles) => new(new ClaimsIdentity(
        roles.Select(r => new Claim("role", r)).Append(new Claim("sub", "u1")).Append(new Claim("tenant_id", "t1")), "test", "sub", "role"));

    [Fact]
    public void Roles_claims_and_role_capabilities_come_from_the_declaration()
    {
        var model = new Model().BuildAuthorization();
        Assert.Equal(new[] { "customer", "manager" }, model.Roles.ToArray());
        Assert.Equal("customer_id", model.Claims.Single().ClaimName);
        Assert.Equal(new[] { "Customer.read" }, model.RoleCapabilities("customer").Select(c => c.Capability).ToArray());
        Assert.Equal(new[] { "Customer.read", "Customer.update" }, model.RoleCapabilities("manager").Select(c => c.Capability).ToArray());
        Assert.Empty(model.RoleCapabilities("unknown"));
    }

    [Fact]
    public void Overlay_refines_a_declared_role_without_changing_the_base_model()
    {
        var model = new Model().BuildAuthorization();
        var refined = model.WithOverlay<Actor>(o => o.Role("manager").Fields<Customer>(f => f.Exclude(c => c.Email)));
        var email = FieldId.Create("Customer", "Email");
        Assert.False(refined.CreatePolicy(() => Principal("manager")).CanAccessField(EntityId.Create("Customer"), email));
        Assert.True(model.CreatePolicy(() => Principal("manager")).CanAccessField(EntityId.Create("Customer"), email));
    }

    [Fact]
    public void Overlay_cannot_introduce_a_role() =>
        Assert.Throws<InvalidOperationException>(() => new Model().BuildAuthorization().WithOverlay<Actor>(o => o.Role("admin")));

    [Fact]
    public void Lambda_registration_passes_only_declared_roles_to_the_security_context_factory()
    {
        var seen = new List<FoundgineCaller>();
        var current = Principal("manager", "intruder");
        var services = new ServiceCollection();
        services.AddFoundgineAuthorization(new Model().BuildAuthorization(), a => a
            .Principal(_ => current)
            .SecurityContext((_, caller) => { seen.Add(caller); return null; }));
        using var provider = services.BuildServiceProvider();
        var contexts = provider.GetRequiredService<ISecurityExecutionContextProvider>();

        contexts.GetSecurityExecutionContext();
        Assert.Equal(new[] { "manager" }, seen.Single().Roles.ToArray());
        Assert.Equal("t1", seen.Single().Tenant);

        current = Principal("intruder");
        Assert.Null(contexts.GetSecurityExecutionContext());
        current = new ClaimsPrincipal(new ClaimsIdentity());
        Assert.Null(contexts.GetSecurityExecutionContext());
        Assert.Single(seen);

        Assert.False(provider.GetRequiredService<ISemanticAuthorizationPolicy>().CanAccessEntity(EntityId.Create("Customer")));
    }
}
