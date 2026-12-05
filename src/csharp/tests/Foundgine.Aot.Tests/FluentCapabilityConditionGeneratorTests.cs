using System;
using System.Collections.Generic;
using System.Linq;
using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Aot.Tests.Fluent;

public sealed class FluentCapabilityAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.Claim(actor => actor.CustomerId, "customer_id");
            auth.Role("customer")
                .Read<Customer>((actor, customer) => actor.CustomerId == customer.Id)
                .Update<Customer>()
                .Capability<Customer>("Customer.Export", c => c
                    .When((actor, customer) => actor.CustomerId == customer.Id)
                    .ValidFor(TimeSpan.FromMinutes(5))
                    .RequiresEvidence("amr", "mfa"));
        });
    }
}

public sealed class FluentCapabilityConditionGeneratorTests
{
    private static ClaimsPrincipal Principal(params Claim[] claims) =>
        new(new ClaimsIdentity(claims.Append(new Claim(ClaimTypes.Role, "customer")).Append(new Claim("customer_id", "42")),
            "test", ClaimTypes.Name, ClaimTypes.Role));

    private static AuthorizationDecision Decide(ClaimsPrincipal principal) =>
        GeneratedFluentCapabilityAuthorizationDeclaration.CreateAuthorizationModel()
            .CreatePolicy(() => principal)
            .GetEntityAccess(EntityId.Create("Customer"), AuthorizationOperation.Write, new AuthorizationOperationName("Customer.Export"));

    [Fact]
    public void Generator_emits_schema_version_3_with_the_declared_conditions()
    {
        Assert.Equal(3, GeneratedFluentCapabilityAuthorizationDeclaration.SchemaVersion);
        var grant = GeneratedFluentCapabilityAuthorizationDeclaration.CreateDeclaration().Roles.Single().Grants.Single();
        var condition = Assert.Single(grant.CapabilityConditions!);
        Assert.Equal("Customer.Export", condition.Capability);
        Assert.Equal(300L, condition.MaxAgeSeconds);
        Assert.Equal("auth_time", condition.AuthTimeClaim);
        Assert.NotNull(condition.Predicate);
        Assert.Equal("mfa", Assert.Single(condition.Evidence).Value);
    }

    [Fact]
    public void Generated_policy_enforces_evidence_and_lifetime()
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString();
        var stale = DateTimeOffset.UtcNow.AddHours(-1).ToUnixTimeSeconds().ToString();

        Assert.True(Decide(Principal(new Claim("amr", "mfa"), new Claim("auth_time", now))).IsAllowed);
        Assert.False(Decide(Principal(new Claim("auth_time", now))).IsAllowed);
        Assert.False(Decide(Principal(new Claim("amr", "mfa"), new Claim("auth_time", stale))).IsAllowed);
        Assert.False(Decide(Principal(new Claim("amr", "mfa"))).IsAllowed);
    }
}
