using System.Linq;
using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Authorization.Generation;
using Xunit;

namespace Foundgine.Aot.Tests.Fluent;

public sealed class ShopAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Semantic<OrderLine>(_ => { });
        model.Semantic<Product>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.Claim(actor => actor.CustomerId, "customer_id");
            auth.Role("customer")
                .Read<Customer>((actor, customer) => actor.CustomerId == customer.Id)
                .ReadNested<OrderLine>()
                .Read<Product>();
            auth.Role("manager").Read<Customer>().Read<Product>();
        });
    }

}


public sealed class OverrideShopAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.Role("customer")
                .Read<Customer>((actor, customer) => actor.CustomerId == customer.Id)
                .OverrideReadNested<Customer>();
        });
    }
}

public sealed record ShopActor(int CustomerId);
public sealed record Customer(int Id);
public sealed record OrderLine(int Id);
public sealed record Product(int Id);
public sealed record ShopCategory(string Name);
public sealed record CatalogItem(string Name, ShopCategory Category);

public sealed class FluentWriteAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<CatalogItem>(item => item.HasRelationship(x => x.Category).To<ShopCategory>());
        model.Semantic<ShopCategory>(_ => { });
        model.Authorization<ShopActor>(auth => auth.Role("writer")
            .Read<CatalogItem>().Create<CatalogItem>().Update<CatalogItem>().Delete<CatalogItem>()
            .FieldRead<CatalogItem, string>(item => item.Name)
            .FieldWrite<CatalogItem, string>(item => item.Name)
            .RelationshipRead<CatalogItem, ShopCategory>(item => item.Category)
            .RelationshipWrite<CatalogItem, ShopCategory>(item => item.Category)
            .Capability<CatalogItem>("CatalogItem.Publish"));
    }
}

public sealed class NamedRelationshipAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<NamedSupplier>(supplier =>
            supplier.HasRelationship(x => x.Certifications).To<NamedCertification>().Named("certifications"));
        model.Semantic<NamedCertification>(_ => { });
        model.Authorization<ShopActor>(auth => auth.Role("reader")
            .Read<NamedSupplier>()
            .RelationshipRead<NamedSupplier>("certifications"));
    }
}

public sealed record NamedCertification(string Name);
public sealed record NamedSupplier(IReadOnlyList<NamedCertification> Certifications);

public sealed class FluentFieldAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<CatalogItem>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.Role("allow").Read<CatalogItem>().Fields<CatalogItem>(f => f.ExcludeAll().Include(x => x.Name));
            auth.Role("deny").Read<CatalogItem>().Fields<CatalogItem>(f => { f.Exclude(x => x.Name); });
        });
    }
}

/// <summary>A claim scope on an entity that no role grants anything on: nothing is readable there, so the scope has no rows to narrow.</summary>
public sealed class ScopedWithoutGrantAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Semantic<Product>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.ClaimScope<Customer>("region", x => x.Id);
            auth.Role("reader").Read<Product>();
        });
    }
}

/// <summary>Claim formats declared inline: a scope with a value limit and an evidence requirement with a pattern and length range.</summary>
public sealed class ClaimFormatAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.ClaimScope<Customer>("region", x => x.Id, 3);
            auth.ReadOnlyWhen("scope", "read-only");
            auth.Role("auditor").Read<Customer>()
                .Capability<Customer>("Customer.Audit", c => c.RequiresEvidenceFormat("audit_ref", @"^R-\d+$", 3, 12));
        });
    }
}

// Generated authorization declarations are partial: consumers can add their own discoverable constants/helpers.
public static partial class GeneratedShopAuthorizationDeclaration
{
    public static string ExtensionMarker => "extended";

    public static partial class Roles
    {
        public const string CustomExtension = "custom";
    }
}

public sealed class FluentAuthorizationGeneratorTests
{
    [Fact]
    public void GeneratesStaticRoleAndClaimListsAndAParameterlessFactory()
    {
        Assert.Equal(new[] { "customer", "manager" }, GeneratedShopAuthorizationDeclaration.Roles.All.ToArray());
        Assert.Equal("customer", GeneratedShopAuthorizationDeclaration.Roles.Customer);
        Assert.Equal("customer_id", GeneratedShopAuthorizationDeclaration.Claims.CustomerId);
        Assert.Equal("extended", GeneratedShopAuthorizationDeclaration.ExtensionMarker);
        Assert.Equal("custom", GeneratedShopAuthorizationDeclaration.Roles.CustomExtension);
        var model = GeneratedShopAuthorizationDeclaration.CreateAuthorizationModel();
        Assert.Equal(GeneratedShopAuthorizationDeclaration.Roles.All.ToArray(), model.Roles.ToArray());
    }

    [Fact]
    public void GeneratedFieldSelectionMatchesTheFluentRuntime()
    {
        var generated = GeneratedFluentFieldAuthorizationDeclaration.CreateDeclaration();
        var allow = generated.Roles.Single(r => r.Name == "allow").Grants.Single().FieldSelection!;
        var deny = generated.Roles.Single(r => r.Name == "deny").Grants.Single().FieldSelection!;
        Assert.Equal(AuthorizationFieldMode.ExcludeAll, allow.Mode);
        Assert.Equal(AuthorizationFieldMode.IncludeAll, deny.Mode);
        Assert.True(allow.Allows("Name"));
        Assert.False(allow.Allows("Category"));
        Assert.False(deny.Allows("Name"));
    }

    [Fact]
    public void GeneratesDeclarationFromFluentCallsWithoutAnIrAttribute()
    {
        Assert.Equal(2, GeneratedShopAuthorizationDeclaration.SchemaVersion);
        var declaration = GeneratedShopAuthorizationDeclaration.CreateDeclaration();
        Assert.Equal("ShopActor", declaration.ActorType);
        Assert.Equal("customer_id", declaration.Claims.Single().ClaimName);
        Assert.Equal(AuthorizationScalarType.Int32, declaration.Claims.Single().ScalarType);
        Assert.Equal(3, declaration.Entities.Count);
        Assert.Equal(2, declaration.Roles.Count);
        Assert.Contains(declaration.Roles.SelectMany(role => role.Grants), grant => grant.Scope == AuthorizationGrantScope.Nested);
        Assert.Contains(declaration.Roles.SelectMany(role => role.Grants), grant => grant.Predicate is not null);

        var generated = GeneratedShopAuthorizationDeclaration.CreateAuthorizationModel(new Dictionary<string, Type>
        {
            [nameof(Customer)] = typeof(Customer), [nameof(OrderLine)] = typeof(OrderLine), [nameof(Product)] = typeof(Product)
        });
        Assert.Contains("customer", generated.Roles);
        Assert.Contains("manager", generated.Roles);
        Assert.Equal(3, generated.Entities.Count);

        var principal = new ClaimsPrincipal(new ClaimsIdentity(new[]
        {
            new Claim(ClaimTypes.Role, "customer"), new Claim("customer_id", "42")
        }, "test", ClaimTypes.Name, ClaimTypes.Role));
        var policy = generated.CreatePolicy(() => principal);
        Assert.True(policy.CanAccessEntity(EntityId.Create("Customer")));
        var generatedPredicate = policy.GetPredicate(EntityId.Create("Customer"), AuthorizationOperation.Read);
        Assert.NotNull(generatedPredicate);
        var runtime = new ShopAuthorizationModel().BuildAuthorization();
        var runtimePredicate = runtime.CreatePolicy(() => principal).GetPredicate(EntityId.Create("Customer"), AuthorizationOperation.Read);
        Assert.Equal(runtimePredicate, generatedPredicate);
    }
    [Fact]
    public void Write_only_member_grants_do_not_narrow_reads_and_read_only_grants_do_not_narrow_writes()
    {
        AuthorizationGrantIr Grant(AuthorizationOperationIr[] ops, params AuthorizationMemberGrantIr[] fields) =>
            new("Product", ops, AuthorizationGrantScope.Root, null, fields,
                Array.Empty<AuthorizationMemberGrantIr>(), Array.Empty<string>());
        var read = AuthorizationOperationIr.Read;
        var update = AuthorizationOperationIr.Update;
        var declaration = new AuthorizationDeclarationIr(1, "ShopActor", Array.Empty<AuthorizationClaimIr>(),
            new[] { new AuthorizationEntityIr("Product", nameof(Product)) },
            new[]
            {
                new AuthorizationRoleIr("writeOnlyNarrowing", new[] { Grant(new[] { read, update },
                    new AuthorizationMemberGrantIr("Name", new[] { update })) }),
                new AuthorizationRoleIr("readOnlyNarrowing", new[] { Grant(new[] { read, update },
                    new AuthorizationMemberGrantIr("Name", new[] { read })) })
            }, Array.Empty<AuthorizationOverlayIr>());
        var model = FoundgineAuthorizationModel.FromGeneratedDeclaration(declaration,
            new Dictionary<string, Type> { [nameof(Product)] = typeof(Product) });
        var entity = EntityId.Create("Product");
        var name = FieldId.Create("Product", "Name");
        var price = FieldId.Create("Product", "Price");
        ISemanticAuthorizationPolicy PolicyFor(string role) => model.CreatePolicy(() =>
            new ClaimsPrincipal(new ClaimsIdentity(new[] { new Claim(ClaimTypes.Role, role) }, "test", ClaimTypes.Name, ClaimTypes.Role)));

        var writer = PolicyFor("writeOnlyNarrowing");
        Assert.True(writer.CanAccessField(entity, name));
        Assert.True(writer.CanAccessField(entity, price));      // reads stay broad
        Assert.True(writer.CanWriteField(entity, name));
        Assert.False(writer.CanWriteField(entity, price));      // writes are narrowed

        var reader = PolicyFor("readOnlyNarrowing");
        Assert.True(reader.CanAccessField(entity, name));
        Assert.False(reader.CanAccessField(entity, price));     // reads are narrowed
        Assert.True(reader.CanWriteField(entity, price));       // writes stay broad
    }

    [Fact]
    public void GeneratedPolicyEnforcesEntityFieldRelationshipAndNamedCapabilityGrants()
    {
        var declaration = new AuthorizationDeclarationIr(1, "ShopActor", Array.Empty<AuthorizationClaimIr>(),
            new[] { new AuthorizationEntityIr("Product", nameof(Product)) },
            new[] { new AuthorizationRoleIr("manager", new[] {
                new AuthorizationGrantIr("Product", new[] { AuthorizationOperationIr.Read, AuthorizationOperationIr.Update },
                    AuthorizationGrantScope.Root, null,
                    new[] { new AuthorizationMemberGrantIr("Name", new[] { AuthorizationOperationIr.Read, AuthorizationOperationIr.Update }) },
                    new[] { new AuthorizationMemberGrantIr("Orders", new[] { AuthorizationOperationIr.Read }) },
                    new[] { "Product.Approve" })
            }), new AuthorizationRoleIr("auditor", new[] {
                new AuthorizationGrantIr("Product", new[] { AuthorizationOperationIr.Read }, AuthorizationGrantScope.Root, null,
                    Array.Empty<AuthorizationMemberGrantIr>(), Array.Empty<AuthorizationMemberGrantIr>(), Array.Empty<string>())
            }) }, Array.Empty<AuthorizationOverlayIr>());
        var model = FoundgineAuthorizationModel.FromGeneratedDeclaration(declaration,
            new Dictionary<string, Type> { [nameof(Product)] = typeof(Product) });
        var principal = new ClaimsPrincipal(new ClaimsIdentity(new[] { new Claim(ClaimTypes.Role, "manager"), new Claim(ClaimTypes.Role, "auditor") }, "test", ClaimTypes.Name, ClaimTypes.Role));
        var policy = model.CreatePolicy(() => principal);
        var entity = EntityId.Create("Product");
        Assert.True(policy.CanAccessEntity(entity));
        Assert.True(policy.CanWriteEntity(entity));
        Assert.True(policy.CanAccessField(entity, FieldId.Create("Product", "Name")));
        Assert.True(policy.CanWriteField(entity, FieldId.Create("Product", "Name")));
        Assert.False(policy.CanAccessField(entity, FieldId.Create("Product", "Price")));
        Assert.True(policy.CanAccessRelationship(entity, RelationshipId.Create("Product", "Orders")));
        Assert.False(policy.CanAccessRelationship(entity, RelationshipId.Create("Product", "Supplier")));
        Assert.Equal(AuthorizationDecision.Allowed, policy.GetEntityAccess(entity, AuthorizationOperation.Write, new AuthorizationOperationName("Product.Approve")));
        Assert.Equal(AuthorizationDecision.Denied, policy.GetEntityAccess(entity, AuthorizationOperation.Write, new AuthorizationOperationName("Product.Delete")));
    }


    [Fact]
    public void Explicit_override_replaces_the_prior_entity_grant_during_generation()
    {
        var declaration = GeneratedOverrideShopAuthorizationDeclaration.CreateDeclaration();
        var grant = Assert.Single(Assert.Single(declaration.Roles).Grants);
        Assert.Equal(AuthorizationGrantScope.Nested, grant.Scope);
        Assert.Null(grant.Predicate);

        var runtime = new OverrideShopAuthorizationModel().BuildAuthorization();
        Assert.Contains("customer", runtime.Roles);
    }

    [Fact]
    public void Fluent_write_field_relationship_and_capability_grants_reach_runtime_policy()
    {
        var authorization = new FluentWriteAuthorizationModel().BuildAuthorization();
        var principal = new ClaimsPrincipal(new ClaimsIdentity(new[] { new Claim(ClaimTypes.Role, "writer") }, "test", ClaimTypes.Name, ClaimTypes.Role));
        var policy = authorization.CreatePolicy(() => principal);
        var entity = EntityId.Create("CatalogItem");
        Assert.True(policy.CanWriteEntity(entity));
        Assert.True(policy.CanWriteField(entity, FieldId.Create("CatalogItem", "Name")));
        Assert.True(policy.CanAccessField(entity, FieldId.Create("CatalogItem", "Name")));
        Assert.True(policy.CanWriteRelationship(entity, RelationshipId.Create("CatalogItem", "Category")));
        Assert.True(policy.CanAccessRelationship(entity, RelationshipId.Create("CatalogItem", "Category")));
        Assert.Equal(AuthorizationDecision.Allowed,
            policy.GetEntityAccess(entity, AuthorizationOperation.Write, new AuthorizationOperationName("CatalogItem.Publish")));
    }

    [Fact]
    public void Fluent_write_field_relationship_and_capability_declarations_are_extracted_to_ir()
    {
        var declaration = GeneratedFluentWriteAuthorizationDeclaration.CreateDeclaration();
        var grant = Assert.Single(Assert.Single(declaration.Roles).Grants);
        Assert.Contains(AuthorizationOperationIr.Read, grant.Operations);
        Assert.Contains(AuthorizationOperationIr.Create, grant.Operations);
        Assert.Contains(AuthorizationOperationIr.Update, grant.Operations);
        Assert.Contains(AuthorizationOperationIr.Delete, grant.Operations);
        Assert.Contains(grant.Fields, x => x.Member == nameof(CatalogItem.Name) && x.Operations.Contains(AuthorizationOperationIr.Read));
        Assert.Contains(grant.Fields, x => x.Member == nameof(CatalogItem.Name) && x.Operations.Contains(AuthorizationOperationIr.Update));
        Assert.Contains(grant.Relationships, x => x.Member == nameof(CatalogItem.Category) && x.Operations.Contains(AuthorizationOperationIr.Read));
        Assert.Contains(grant.Relationships, x => x.Member == nameof(CatalogItem.Category) && x.Operations.Contains(AuthorizationOperationIr.Update));
        Assert.Contains("CatalogItem.Publish", grant.Capabilities);
    }

    [Fact]
    public void Generated_none_scope_write_grant_does_not_become_a_query_root()
    {
        var declaration = new AuthorizationDeclarationIr(1, "ShopActor", [], [new("Product", nameof(Product))],
            [new("writer", [new("Product", [AuthorizationOperationIr.Create], AuthorizationGrantScope.None, null, [], [], [])])], []);
        var model = FoundgineAuthorizationModel.FromGeneratedDeclaration(declaration,
            new Dictionary<string, Type> { [nameof(Product)] = typeof(Product) });
        Assert.Empty(model.RootRoles("Product"));
    }

    [Fact]
    public void Semantic_relationship_names_are_preserved_and_validated()
    {
        var authorization = new NamedRelationshipAuthorizationModel().BuildAuthorization();
        var declaration = GeneratedNamedRelationshipAuthorizationDeclaration.CreateDeclaration();
        var grant = declaration.Roles.Single().Grants.Single();
        Assert.Equal("certifications", grant.Relationships.Single().Member);

        var principal = new ClaimsPrincipal(new ClaimsIdentity(
            [new Claim(ClaimTypes.Role, "reader")], "test", "name", ClaimTypes.Role));
        var policy = authorization.CreatePolicy(() => principal);
        Assert.True(policy.CanAccessRelationship(EntityId.Create("NamedSupplier"), RelationshipId.Create("NamedSupplier", "certifications")));
        Assert.False(policy.CanAccessRelationship(EntityId.Create("NamedSupplier"), RelationshipId.Create("NamedSupplier", "incidents")));
    }

}

/// <summary>A foreach over a literal role list must produce exactly what writing each role out would.</summary>
public sealed class LoopAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Semantic<Product>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.Role("customer").Read<Product>();

            foreach (var staff in new[] { "analyst", "operator" })
                auth.Role(staff)
                    .Read<Customer>()
                    .Read<Product>();
        });
    }
}

public sealed class FluentAuthorizationRoleLoopTests
{
    [Fact]
    public void Literal_foreach_expands_to_one_role_per_name()
    {
        Assert.Equal(
            new[] { "analyst", "customer", "operator" },
            GeneratedLoopAuthorizationDeclaration.Roles.All.ToArray());
    }

    [Fact]
    public void Expanded_roles_carry_the_same_grants()
    {
        var declaration = GeneratedLoopAuthorizationDeclaration.CreateDeclaration();
        var analyst = declaration.Roles.Single(r => r.Name == "analyst");
        var op = declaration.Roles.Single(r => r.Name == "operator");

        Assert.Equal(
            analyst.Grants.Select(g => g.EntityId.ToString()).OrderBy(x => x).ToArray(),
            op.Grants.Select(g => g.EntityId.ToString()).OrderBy(x => x).ToArray());
        Assert.Equal(2, analyst.Grants.Count);
    }
}

public static class ConstRoleNames
{
    public const string Reviewer = "reviewer";
}

/// <summary>Role names given as compile-time constants must be honoured, not skipped.</summary>
public sealed class ConstRoleAuthorizationModel : FoundgineModel
{
    private const string Auditor = "auditor";

    public override void Configure(FoundgineModelBuilder model)
    {
        model.Semantic<Product>(_ => { });
        model.Authorization<ShopActor>(auth =>
        {
            auth.Role(Auditor).Read<Product>();
            auth.Role(ConstRoleNames.Reviewer).Read<Product>();
        });
    }
}

public sealed class FluentAuthorizationConstRoleTests
{
    [Fact]
    public void Const_role_names_reach_the_generated_declaration()
    {
        Assert.Equal(
            new[] { "auditor", "reviewer" },
            GeneratedConstRoleAuthorizationDeclaration.Roles.All.ToArray());
    }
}

/// <summary>Authorization declared inside per-entity extension methods is found by following the calls from Configure.</summary>
public static class PerEntityAuthorizationExtensions
{
    public static FoundgineModelBuilder ConfigureProductAccess(this FoundgineModelBuilder model)
    {
        model.Semantic<Product>(_ => { });
        model.Authorization<ShopActor>(auth => auth.Role("buyer").Read<Product>());
        return model;
    }

    public static FoundgineModelBuilder ConfigureCustomerAccess(this FoundgineModelBuilder model)
    {
        model.Semantic<Customer>(_ => { });
        model.Authorization<ShopActor>(auth => auth.Role("buyer").Read<Customer>((actor, customer) => actor.CustomerId == customer.Id));
        return model;
    }
}

public sealed class PerEntityAuthorizationModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model) =>
        model.ConfigureProductAccess().ConfigureCustomerAccess();
}

public sealed class FluentAuthorizationPerEntityTests
{
    [Fact]
    public void Authorization_in_per_entity_methods_merges_into_one_declaration()
    {
        var declaration = GeneratedPerEntityAuthorizationDeclaration.CreateDeclaration();
        var buyer = Assert.Single(declaration.Roles);

        Assert.Equal("buyer", buyer.Name);
        Assert.Equal(2, buyer.Grants.Count);
    }

    [Fact]
    public void A_claim_scope_on_an_entity_no_role_grants_does_not_fail_the_factory()
    {
        var model = GeneratedScopedWithoutGrantAuthorizationDeclaration.CreateAuthorizationModel();
        var principal = new ClaimsPrincipal(new ClaimsIdentity(new[] { new Claim(ClaimTypes.Role, "reader") }, "test", ClaimTypes.Name, ClaimTypes.Role));
        var policy = model.CreatePolicy(() => principal);

        Assert.True(policy.CanAccessEntity(EntityId.Create("Product")));
        Assert.False(policy.CanAccessEntity(EntityId.Create("Customer")));
        Assert.Null(policy.GetPredicate(EntityId.Create("Product"), AuthorizationOperation.Read));

        // The scope's claim name stays a valid allow-list name even though it narrows nothing.
        var scoped = model.CreatePolicy("reader", new Dictionary<string, string> { ["tenant_id"] = "t" },
            allowLists: new Dictionary<string, IReadOnlyCollection<string>> { ["region"] = ["1"] });
        Assert.True(scoped.CanAccessEntity(EntityId.Create("Product")));
    }

    [Fact]
    public void Claim_formats_reach_the_declaration_and_the_generated_model()
    {
        Assert.Equal("region", GeneratedClaimFormatAuthorizationDeclaration.Claims.Region);
        Assert.Equal("scope", GeneratedClaimFormatAuthorizationDeclaration.Claims.Scope);
        Assert.Equal("audit_ref", GeneratedClaimFormatAuthorizationDeclaration.Claims.AuditRef);

        var evidence = GeneratedClaimFormatAuthorizationDeclaration.CreateDeclaration().Roles.Single().Grants
            .SelectMany(grant => grant.CapabilityConditions ?? []).Single().Evidence.Single();
        Assert.Equal("audit_ref", evidence.ClaimName);
        Assert.Equal(@"^R-\d+$", evidence.Pattern);
        Assert.Equal(3, evidence.MinLength);
        Assert.Equal(12, evidence.MaxLength);

        var model = GeneratedClaimFormatAuthorizationDeclaration.CreateAuthorizationModel();
        Assert.True(model.ValidateClaim("audit_ref", "R-123")!.IsValid);
        Assert.False(model.ValidateClaim("audit_ref", "X-123")!.IsValid);
        Assert.False(model.ValidateClaim("audit_ref", "R-1234567890123")!.IsValid);
        Assert.Equal(new[] { 1, 2, 3 }, Assert.IsType<int[]>(model.ValidateClaim("region", "1,2,3")!.Value));
        Assert.False(model.ValidateClaim("region", "1,2,3,4")!.IsValid);
        Assert.False(model.ValidateClaim("region", "abc")!.IsValid);
    }
}
