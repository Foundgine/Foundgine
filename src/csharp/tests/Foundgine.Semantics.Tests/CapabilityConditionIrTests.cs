using Foundgine.Runtime.Authorization.Generation;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class CapabilityConditionIrTests
{
    private static AuthorizationDeclarationIr Declaration(int version, params AuthorizationCapabilityConditionIr[] conditions) =>
        new(version, "ShopActor", [new("CustomerId", "customer_id", AuthorizationScalarType.Int32)],
            [new("Order", "Shop.Order")],
            [new("customer", [new("Order", [AuthorizationOperationIr.Read, AuthorizationOperationIr.Update], AuthorizationGrantScope.Root,
                null, [], [], ["Order.Cancel"], null, conditions)])], []);

    private static AuthorizationCapabilityConditionIr Condition(long? maxAge = 300, string? claim = "auth_time", string? evidence = "mfa") =>
        new("Order.Cancel", null, maxAge, claim, evidence is null ? [] : [new AuthorizationEvidenceIr("amr", evidence)]);

    [Fact]
    public void Conditions_require_schema_version_3()
    {
        Assert.NotEmpty(Declaration(2, Condition()).Validate());
        Assert.Empty(Declaration(AuthorizationDeclarationIr.CapabilityConditionsSchemaVersion, Condition()).Validate());
    }

    [Fact]
    public void Conditions_for_an_undeclared_capability_or_a_non_positive_lifetime_are_rejected()
    {
        Assert.NotEmpty(Declaration(3, Condition() with { Capability = "Order.Refund" }).Validate());
        Assert.NotEmpty(Declaration(3, Condition(maxAge: 0)).Validate());
        Assert.NotEmpty(Declaration(3, Condition(claim: null)).Validate());
    }

    [Fact]
    public void Json_reader_round_trips_conditions()
    {
        const string json = """
        {"schemaVersion":3,"actorType":"ShopActor","claims":[{"member":"CustomerId","claimName":"customer_id","scalarType":"int32"}],
         "entities":[{"semanticId":"Order","sourceType":"Shop.Order"}],
         "roles":[{"name":"customer","grants":[{"entityId":"Order","operations":["read"],"scope":"root","capabilities":["Order.Cancel"],
           "capabilityConditions":[{"capability":"Order.Cancel","maxAgeSeconds":300,"authTimeClaim":"auth_time","evidence":[{"claim":"amr","value":"mfa"}]}]}]}],
         "overlays":[]}
        """;
        var condition = Assert.Single(AuthorizationDeclarationIrJson.Deserialize(json).Roles[0].Grants[0].CapabilityConditions!);
        Assert.Equal(300L, condition.MaxAgeSeconds);
        Assert.Equal("mfa", condition.Evidence[0].Value);
    }

    [Fact]
    public void Narrowing_keeps_the_stricter_lifetime_and_all_evidence()
    {
        var left = Declaration(3, Condition(600, evidence: "mfa")).Roles[0];
        var right = Declaration(3, Condition(300, evidence: "hwk")).Roles[0] with { Name = "limited" };
        var ir = Declaration(3) with
        {
            Roles = [left, right],
            Overlays = [new AuthorizationOverlayIr(AuthorizationOverlayOperation.Narrow, "customer", "limited")]
        };

        var resolved = ir.ResolveOverlays().Roles.Single(x => x.Name == "customer").Grants[0].CapabilityConditions!.Single();
        Assert.Equal(300L, resolved.MaxAgeSeconds);
        Assert.Equal(2, resolved.Evidence.Count);
    }

    [Fact]
    public void Narrowing_lifetimes_measured_from_different_claims_drops_the_capability()
    {
        var left = Declaration(3, Condition(600, "auth_time")).Roles[0];
        var right = Declaration(3, Condition(300, "iat")).Roles[0] with { Name = "limited" };
        var ir = Declaration(3) with
        {
            Roles = [left, right],
            Overlays = [new AuthorizationOverlayIr(AuthorizationOverlayOperation.Narrow, "customer", "limited")]
        };

        Assert.Empty(ir.ResolveOverlays().Roles.Single(x => x.Name == "customer").Grants[0].Capabilities);
    }
}
