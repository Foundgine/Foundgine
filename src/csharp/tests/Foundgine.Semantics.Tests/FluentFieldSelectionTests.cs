using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class FluentFieldSelectionTests
{
    private sealed class Customer { public int Id { get; set; } public string Name { get; set; } = ""; public string Email { get; set; } = ""; }
    private sealed record Actor(int CustomerId);

    private sealed class Model(Action<FoundgineAuthorizationBuilder<Actor>> declare) : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model)
        {
            model.Semantic<Customer>(entity => entity.ToEntity("Customer"));
            model.Authorization<Actor>(declare);
        }
    }

    private static string[] Readable(Action<FoundgineAuthorizationBuilder<Actor>> declare, params string[] roles)
    {
        var principal = new ClaimsPrincipal(new ClaimsIdentity(roles.Select(r => new Claim("role", r)), "test", "sub", "role"));
        var policy = new Model(declare).BuildAuthorization().CreatePolicy(() => principal);
        return new[] { "Id", "Name", "Email" }
            .Where(f => policy.CanAccessField(EntityId.Create("Customer"), FieldId.Create("Customer", f))).ToArray();
    }

    [Fact]
    public void Every_field_is_included_by_default() =>
        Assert.Equal(new[] { "Id", "Name", "Email" }, Readable(a => a.Role("r").Read<Customer>(), "r"));

    [Fact]
    public void Exclude_removes_only_the_named_fields() =>
        Assert.Equal(new[] { "Id", "Name" }, Readable(a => a.Role("r").Read<Customer>().Fields<Customer>(f => f.Exclude(x => x.Email)), "r"));

    [Fact]
    public void ExcludeAll_then_Include_is_an_allow_list_and_may_precede_the_read() =>
        Assert.Equal(new[] { "Id", "Name" }, Readable(a => a.Role("r").Fields<Customer>(f => f.ExcludeAll().Include(x => x.Id, x => x.Name)).Read<Customer>(), "r"));

    [Fact]
    public void IncludeAll_resets_earlier_calls() =>
        Assert.Equal(new[] { "Id", "Name", "Email" }, Readable(a => a.Role("r").Read<Customer>().Fields<Customer>(f => f.ExcludeAll().IncludeAll()), "r"));

    [Fact]
    public void Include_without_a_prior_exclusion_is_rejected_instead_of_silently_granting_everything() =>
        Assert.Throws<InvalidOperationException>(() => new Model(a => a.Role("r").Read<Customer>().Fields<Customer>(f => f.Include(x => x.Id))).Build());

    [Fact]
    public void Field_selection_grants_no_read_by_itself() =>
        Assert.Empty(Readable(a => a.Role("r").Fields<Customer>(f => f.IncludeAll()), "r"));

    [Fact]
    public void Another_role_does_not_re_expose_an_excluded_field() =>
        Assert.Equal(new[] { "Id", "Name" }, Readable(a =>
        {
            a.Role("restricted").Read<Customer>().Fields<Customer>(f => f.Exclude(x => x.Email));
            a.Role("broad").Read<Customer>();
        }, "restricted", "broad"));

    [Fact]
    public void Selection_applies_to_writes()
    {
        var principal = new ClaimsPrincipal(new ClaimsIdentity([new Claim("role", "r")], "test", "sub", "role"));
        var policy = new Model(a => a.Role("r").Read<Customer>().Update<Customer>().Fields<Customer>(f => f.Exclude(x => x.Email)))
            .BuildAuthorization().CreatePolicy(() => principal);
        Assert.True(policy.CanWriteField(EntityId.Create("Customer"), FieldId.Create("Customer", "Name")));
        Assert.False(policy.CanWriteField(EntityId.Create("Customer"), FieldId.Create("Customer", "Email")));
    }
}
