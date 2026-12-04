using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class FluentCapabilityConditionTests
{
    private sealed class Order { public int CustomerId { get; set; } public int Region { get; set; } }
    private sealed record Actor(int CustomerId, int Region);

    private sealed class Clock(DateTimeOffset now) : TimeProvider
    {
        public DateTimeOffset Now { get; set; } = now;
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private static readonly DateTimeOffset Start = new(2026, 12, 5, 12, 0, 0, TimeSpan.Zero);
    private static readonly AuthorizationOperationName Cancel = new("Order.Cancel");
    private static readonly EntityId OrderId = EntityId.Create("Order");

    private sealed class ShopModel(Action<FoundgineCapabilityBuilder<Actor, Order>> configure) : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model)
        {
            model.Semantic<Order>(entity => entity.ToEntity("Order"));
            model.Authorization<Actor>(auth =>
            {
                auth.Claim(actor => actor.CustomerId, "customer_id");
                auth.Claim(actor => actor.Region, "region");
                auth.Role("customer")
                    .Read<Order>((actor, order) => actor.CustomerId == order.CustomerId)
                    .Update<Order>()
                    .Capability<Order>("Order.Cancel", configure);
            });
        }
    }

    private static ClaimsPrincipal Principal(params Claim[] claims) =>
        new(new ClaimsIdentity(claims.Append(new Claim("role", "customer")), "test", "sub", "role"));

    private static AuthorizationDecision Decide(Action<FoundgineCapabilityBuilder<Actor, Order>> configure, ClaimsPrincipal principal, Clock? clock = null) =>
        new ShopModel(configure).BuildAuthorization().CreatePolicy(() => principal, clock)
            .GetEntityAccess(OrderId, AuthorizationOperation.Write, Cancel);

    [Fact]
    public void Capability_predicate_narrows_the_entity_predicate()
    {
        var decision = Decide(c => c.When((actor, order) => actor.Region == order.Region),
            Principal(new Claim("customer_id", "42"), new Claim("region", "3")));

        Assert.Equal(AuthorizationAccess.Conditional, decision.Access);
        Assert.Equal(AuthorizationPredicateKind.And, decision.Predicate!.Kind);
    }

    [Fact]
    public void Capability_predicate_with_a_missing_claim_denies_every_row()
    {
        var decision = Decide(c => c.When((actor, order) => actor.Region == order.Region),
            Principal(new Claim("customer_id", "42")));

        Assert.Equal(AuthorizationAccess.Conditional, decision.Access);
        Assert.Equal(AuthorizationPredicateKind.And, decision.Predicate!.Kind);
        Assert.Equal(AuthorizationPredicateKind.Constant, decision.Predicate.Right!.Kind);
        Assert.Equal("false", decision.Predicate.Right.Value);
    }

    [Fact]
    public void Capability_is_effective_only_within_its_lifetime()
    {
        var clock = new Clock(Start);
        var principal = Principal(new Claim("customer_id", "42"), new Claim("auth_time", Start.AddMinutes(-4).ToUnixTimeSeconds().ToString()));

        Assert.True(Decide(c => c.ValidFor(TimeSpan.FromMinutes(5)), principal, clock).IsAllowed);
        clock.Now = Start.AddMinutes(2);
        Assert.False(Decide(c => c.ValidFor(TimeSpan.FromMinutes(5)), principal, clock).IsAllowed);
    }

    [Fact]
    public void Missing_malformed_or_future_authentication_time_denies_the_capability()
    {
        var clock = new Clock(Start);
        foreach (var claims in new[]
                 {
                     new[] { new Claim("customer_id", "42") },
                     new[] { new Claim("customer_id", "42"), new Claim("auth_time", "yesterday") },
                     new[] { new Claim("customer_id", "42"), new Claim("auth_time", Start.AddHours(1).ToUnixTimeSeconds().ToString()) }
                 })
            Assert.False(Decide(c => c.ValidFor(TimeSpan.FromMinutes(5)), Principal(claims), clock).IsAllowed);
    }

    [Fact]
    public void Evidence_claim_must_be_present_and_match_the_required_value()
    {
        void Configure(FoundgineCapabilityBuilder<Actor, Order> c) => c.RequiresEvidence("amr", "mfa");

        Assert.False(Decide(Configure, Principal(new Claim("customer_id", "42"))).IsAllowed);
        Assert.False(Decide(Configure, Principal(new Claim("customer_id", "42"), new Claim("amr", "pwd"))).IsAllowed);
        Assert.True(Decide(Configure, Principal(new Claim("customer_id", "42"), new Claim("amr", "pwd"), new Claim("amr", "mfa"))).IsAllowed);
    }

    [Fact]
    public void Capability_conditions_do_not_grant_the_capability_to_anonymous_callers()
    {
        var model = new ShopModel(c => c.RequiresEvidence("amr")).BuildAuthorization();
        var anonymous = new ClaimsPrincipal(new ClaimsIdentity());

        Assert.False(model.CreatePolicy(() => anonymous).GetEntityAccess(OrderId, AuthorizationOperation.Write, Cancel).IsAllowed);
        Assert.False(model.CreatePolicy(() => null).GetEntityAccess(OrderId, AuthorizationOperation.Write, Cancel).IsAllowed);
    }

    [Fact]
    public void Invalid_declarations_fail_when_the_model_is_built()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new ShopModel(c => c.ValidFor(TimeSpan.Zero)).BuildAuthorization());
        Assert.Throws<InvalidOperationException>(() => new ShopModel(c => c.ValidFor(TimeSpan.FromMinutes(1)).ValidFor(TimeSpan.FromMinutes(2))).BuildAuthorization());
        Assert.Throws<InvalidOperationException>(() => new ShopModel(c => c.When((actor, order) => actor.Region == 1)).BuildAuthorization());
    }
}
