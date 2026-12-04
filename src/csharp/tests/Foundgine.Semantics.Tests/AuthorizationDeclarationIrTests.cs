using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Authorization.Generation;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class AuthorizationDeclarationIrTests
{
    [Fact]
    public void Valid_contract_accepts_root_read_and_known_entity()
    {
        var ir = new AuthorizationDeclarationIr(1, "ShopActor",
            [new("CustomerId", "customer_id", AuthorizationScalarType.Int32)],
            [new("Customer", "Shop.Customer")],
            [new("customer", [new("Customer", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Root,
                new AuthorizationPredicateIr.Equal(new AuthorizationPredicateIr.Resource("Id"), new AuthorizationPredicateIr.Actor("CustomerId")),
                [], [], [])])], []);

        Assert.Empty(ir.Validate());
    }

    [Fact]
    public void Normalize_orders_declarations_deterministically()
    {
        var ir = new AuthorizationDeclarationIr(1, "ShopActor", [],
            [new("Z", "Shop.Z"), new("A", "Shop.A")],
            [new("z-role", []), new("a-role", [])], []);

        var normalized = ir.Normalize();
        Assert.Equal(["A", "Z"], normalized.Entities.Select(x => x.SemanticId));
        Assert.Equal(["a-role", "z-role"], normalized.Roles.Select(x => x.Name));
    }

    [Fact]
    public void Contract_rejects_unknown_entities_duplicate_grants_and_root_without_read()
    {
        var ir = new AuthorizationDeclarationIr(1, "ShopActor", [], [new("Customer", "Shop.Customer")],
            [new("customer", [
                new("Missing", [], AuthorizationGrantScope.None, null, [], [], []),
                new("Customer", [], AuthorizationGrantScope.Root, null, [], [], [])])], []);

        var errors = ir.Validate();
        Assert.Contains(errors, x => x.Contains("unknown entity 'Missing'", StringComparison.Ordinal));
        Assert.Contains(errors, x => x.Contains("root scope", StringComparison.Ordinal));
    }

    [Fact]
    public void Narrow_overlay_intersects_operations_members_and_capabilities()
    {
        var broad = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read, AuthorizationOperationIr.Update],
            AuthorizationGrantScope.Root, null,
            [new("Name", [AuthorizationOperationIr.Read, AuthorizationOperationIr.Update]), new("Price", [AuthorizationOperationIr.Read])],
            [], ["Product.Edit", "Product.Approve"]);
        var constraint = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Nested,
            new AuthorizationPredicateIr.Equal(new AuthorizationPredicateIr.Actor("TenantId"), new AuthorizationPredicateIr.Resource("TenantId")),
            [new("Name", [AuthorizationOperationIr.Read])], [], ["Product.Approve"]);
        var ir = new AuthorizationDeclarationIr(1, "Actor", [], [new("Product", "Sample.Product")],
            [new("base", [broad]), new("constraint", [constraint])],
            [new(AuthorizationOverlayOperation.Narrow, "base", "constraint")]);

        var resolved = ir.ResolveOverlays();
        var grant = Assert.Single(Assert.Single(resolved.Roles, x => x.Name == "base").Grants);
        Assert.Equal([AuthorizationOperationIr.Read], grant.Operations);
        Assert.Equal(AuthorizationGrantScope.Nested, grant.Scope);
        Assert.Equal(["Name"], grant.Fields.Select(x => x.Member));
        Assert.Equal(["Product.Approve"], grant.Capabilities);
        Assert.NotNull(grant.Predicate);
        Assert.Empty(resolved.Overlays);
    }

    [Fact]
    public void Add_overlay_reports_duplicate_entity_conflicts()
    {
        var grant = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Root, null, [], [], []);
        var ir = new AuthorizationDeclarationIr(1, "Actor", [], [new("Product", "Sample.Product")],
            [new("base", [grant]), new("extra", [grant])],
            [new(AuthorizationOverlayOperation.Add, "base", "extra")]);
        var error = Assert.Throws<InvalidOperationException>(() => ir.ResolveOverlays());
        Assert.Contains("add conflict", error.Message, StringComparison.Ordinal);
    }


    [Fact]
    public void Normalize_preserves_overlay_order_because_it_is_semantic()
    {
        var ir = new AuthorizationDeclarationIr(1, "Actor", [], [],
            [new("base", []), new("a", []), new("b", [])],
            [new(AuthorizationOverlayOperation.Override, "base", "a"), new(AuthorizationOverlayOperation.Add, "base", "b")]);
        Assert.Equal([AuthorizationOverlayOperation.Override, AuthorizationOverlayOperation.Add],
            ir.Normalize().Overlays.Select(x => x.Operation));
    }


    [Fact]
    public void Narrow_with_disjoint_explicit_field_sets_fails_closed()
    {
        var baseGrant = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Root, null,
            [new("Name", [AuthorizationOperationIr.Read])], [], []);
        var constraint = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Root, null,
            [new("Price", [AuthorizationOperationIr.Read])], [], []);
        var ir = new AuthorizationDeclarationIr(1, "Actor", [], [new("Product", "Sample.Product")],
            [new("base", [baseGrant]), new("constraint", [constraint])],
            [new(AuthorizationOverlayOperation.Narrow, "base", "constraint")]);
        var resolved = ir.ResolveOverlays();
        Assert.Empty(Assert.Single(resolved.Roles, x => x.Name == "base").Grants);
    }


    [Fact]
    public void Generated_model_factory_applies_resolved_overlay_before_policy_creation()
    {
        var baseGrant = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Root, null, [], [], []);
        var constraint = new AuthorizationGrantIr("Product", [AuthorizationOperationIr.Read], AuthorizationGrantScope.Nested, null, [], [], []);
        var declaration = new AuthorizationDeclarationIr(1, "Actor", [], [new("Product", "Sample.Product")],
            [new("base", [baseGrant]), new("constraint", [constraint])],
            [new(AuthorizationOverlayOperation.Narrow, "base", "constraint")]);
        var model = FoundgineAuthorizationModel.FromGeneratedDeclaration(declaration,
            new Dictionary<string, Type> { ["Sample.Product"] = typeof(Product) });
        Assert.Empty(model.RootRoles("Product"));
    }

    private sealed class Product { }

}
