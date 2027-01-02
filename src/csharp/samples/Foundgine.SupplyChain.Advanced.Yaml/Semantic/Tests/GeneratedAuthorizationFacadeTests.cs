using Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;
using Foundgine.Runtime.Authorization.Claims;
using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Advanced.Yaml.Authorization;
using Foundgine.SupplyChain.Advanced.Yaml.Semantics;
using Xunit;
using KeyNotFoundException = System.Collections.Generic.KeyNotFoundException;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

/// <summary>The navigation, policy factory and claim scopes generated from the model configuration.</summary>
public sealed class GeneratedAuthorizationFacadeTests
{
    [Fact]
    public void Generated_field_navigation_and_yaml_relationship_ids_resolve_to_the_semantic_model()
    {
        var supplier = FoundgineAuthorizationModel.Supplier;
        var lot = FoundgineAuthorizationModel.InventoryLot;

        // Supplier.incidents is declared by the shared YAML contract, not the fluent
        // declarations consumed by the compile-time facade generator.
        var supplierIncidents = SupplyChainSemanticModel.Relationship("Supplier", "incidents");
        Assert.Contains(SupplyChainSemanticModel.Model.Get(SupplyChainSemanticModel.Supplier).Relationships,
            relationship => relationship.Id == supplierIncidents);
        Assert.Equal(SupplyChainSemanticModel.Field("InventoryLot", "Quarantined"), lot.InventoryLotQuarantined);
        Assert.Equal(lot.InventoryLotQuarantined, lot.Field(x => x.Quarantined));
        Assert.Equal<EntityId>(SupplyChainSemanticModel.Supplier, supplier);
        Assert.DoesNotContain(SupplyChainSemanticModel.Model.Get(SupplyChainSemanticModel.Supplier).Fields,
            field => field.Name.Equals("Incidents", StringComparison.OrdinalIgnoreCase));
        Assert.Throws<ArgumentException>(() => supplier.Relationship(x => x.Name));
    }

    [Fact]
    public void Every_generated_member_exists_in_the_semantic_model()
    {
        foreach (var property in typeof(SupplyChainEntities).GetProperties())
        {
            var reference = property.GetValue(null)!;
            var entity = SupplyChainSemanticModel.Model.Entities.Single(e => e.Name == property.Name);
            foreach (var member in reference.GetType().GetProperties())
            {
                if (member.PropertyType == typeof(FieldId))
                    Assert.Contains(entity.Fields, f => f.Id.Equals(member.GetValue(reference)));
                if (member.PropertyType == typeof(RelationshipId))
                    Assert.Contains(entity.Relationships, r => r.Id.Equals(member.GetValue(reference)));
            }
        }
    }

    [Fact]
    public void Warehouse_scope_comes_from_configuration_and_an_empty_allow_list_denies_every_row()
    {
        var denied = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.Analyst, warehouseIds: []);
        var scoped = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.Analyst, warehouseIds: ["12"]);
        var lot = FoundgineAuthorizationModel.InventoryLot;

        Assert.Equal("false", denied.GetPredicate(lot, AuthorizationOperation.Read)!.Value);
        Assert.Equal(AuthorizationPredicateKind.Equal, scoped.GetPredicate(lot, AuthorizationOperation.Read)!.Kind);
        Assert.Null(scoped.GetPredicate(FoundgineAuthorizationModel.Product, AuthorizationOperation.Read));
    }

    [Fact]
    public void Extra_claims_cannot_replace_the_tenant_or_add_a_role()
    {
        var claims = new Dictionary<string, string>
        {
            ["TENANT_ID"] = "tenant-b",
            ["role"] = nameof(SupplyChainRole.SupplyChainManager),
            [ClaimTypes.Role] = nameof(SupplyChainRole.SupplyChainManager)
        };
        var policy = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.Customer, claims);

        Assert.False(policy.CanWriteEntity(FoundgineAuthorizationModel.InventoryLot));
        Assert.False(policy.CanAccessEntity(FoundgineAuthorizationModel.Supplier));
    }

    [Fact]
    public void An_undeclared_allow_list_name_is_rejected_instead_of_ignored()
    {
        Assert.Throws<ArgumentException>(() => SupplyChainAuthorization.Model.CreatePolicy(
            nameof(SupplyChainRole.Analyst),
            new Dictionary<string, string> { ["tenant_id"] = "tenant-a" },
            allowLists: new Dictionary<string, IReadOnlyCollection<string>> { ["warehose"] = ["12"] }));
    }

    [Fact]
    public void The_compiled_ir_factory_keeps_the_claim_scope_and_read_only_rules()
    {
        var principal = new ClaimsPrincipal(new ClaimsIdentity(
        [
            new Claim(ClaimTypes.Role, nameof(SupplyChainRole.SupplyChainManager)),
            new Claim("tenant_id", "tenant-a"),
            new Claim("warehouse", "12"),
            new Claim("scope", "read-only")
        ], "test"));
        var policy = GeneratedSupplyChainAuthorizationDeclaration.CreateAuthorizationModel().CreatePolicy(() => principal);
        var lot = FoundgineAuthorizationModel.InventoryLot;

        Assert.False(policy.CanWriteEntity(lot));
        Assert.NotNull(policy.GetPredicate(lot, AuthorizationOperation.Read));
    }


    [Fact]
    public void Generated_factory_accepts_request_level_read_only_and_is_composable_with_claim_rules()
    {
        var policy = SupplyChainAuthorization.CreateReadOnly(
            "tenant-a",
            SupplyChainRole.SupplyChainManager,
            ReconcileEvidence,
            warehouseIds: ["12"]);

        Assert.False(policy.CanWriteEntity(FoundgineAuthorizationModel.InventoryLot));
        Assert.True(policy.CanAccessEntity(FoundgineAuthorizationModel.InventoryLot));
    }

    private static readonly Dictionary<string, string> ReconcileEvidence = new()
    {
        ["reason"] = "Quarterly cycle count discrepancy",
        ["change_ticket"] = "CHG-4821"
    };

    private static readonly AuthorizationOperationName Reconcile = new("inventory.reconcile");

    private static bool Mentions(AuthorizationPredicate? node, AuthorizationPredicateKind kind, string? name = null, string? value = null) =>
        node is not null &&
        ((node.Kind == kind && (name is null || node.Name == name) && (value is null || node.Value == value)) ||
         Mentions(node.Left, kind, name, value) || Mentions(node.Right, kind, name, value));

    [Fact]
    public void Warehouse_scope_narrows_the_named_reconcile_operation()
    {
        var lot = FoundgineAuthorizationModel.InventoryLot;
        var scoped = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager, ReconcileEvidence, warehouseIds: ["12"]);
        var decision = scoped.GetEntityAccess(lot, AuthorizationOperation.Write, Reconcile);

        Assert.Equal(AuthorizationAccess.Conditional, decision.Access);
        Assert.True(Mentions(decision.Predicate, AuthorizationPredicateKind.MemberAccess, "WarehouseId"));
        Assert.True(Mentions(decision.Predicate, AuthorizationPredicateKind.Constant, value: "12"));
    }

    [Fact]
    public void An_empty_warehouse_allow_list_denies_every_row_of_the_named_reconcile_operation()
    {
        var lot = FoundgineAuthorizationModel.InventoryLot;
        var none = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager, ReconcileEvidence, warehouseIds: []);
        var decision = none.GetEntityAccess(lot, AuthorizationOperation.Write, Reconcile);

        Assert.Equal(AuthorizationAccess.Conditional, decision.Access);
        Assert.True(Mentions(decision.Predicate, AuthorizationPredicateKind.Constant, value: "false"));
    }

    [Fact]
    public void Without_a_warehouse_scope_the_named_reconcile_operation_gets_no_warehouse_predicate()
    {
        var lot = FoundgineAuthorizationModel.InventoryLot;
        var unscoped = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager, ReconcileEvidence);
        var decision = unscoped.GetEntityAccess(lot, AuthorizationOperation.Write, Reconcile);

        Assert.True(decision.IsAllowed);
        Assert.False(Mentions(decision.Predicate, AuthorizationPredicateKind.MemberAccess, "WarehouseId"));
    }

    [Fact]
    public void A_warehouse_scope_cannot_stand_in_for_the_evidence_the_named_operation_requires()
    {
        var lot = FoundgineAuthorizationModel.InventoryLot;
        var scopedNoEvidence = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager, warehouseIds: ["12"]);

        Assert.False(scopedNoEvidence.GetEntityAccess(lot, AuthorizationOperation.Write, Reconcile).IsAllowed);
    }

    [Fact]
    public void Role_permissions_list_the_named_operation_and_its_evidence()
    {
        var manager = SupplyChainAuthorization.Permissions(SupplyChainRole.SupplyChainManager).Entity("InventoryLot");
        var capability = Assert.Single(manager.Capabilities, c => c.Name == "inventory.reconcile");

        Assert.True(manager.Declares("inventory.reconcile"));
        Assert.Contains("reason", capability.EvidenceClaims);
        Assert.Contains("change_ticket", capability.EvidenceClaims);
        Assert.False(SupplyChainAuthorization.Permissions(SupplyChainRole.WarehouseOperator).Entity("InventoryLot").Declares("inventory.reconcile"));
    }

    [Fact]
    public void Role_permissions_answer_field_and_relationship_questions_directly()
    {
        var manager = SupplyChainAuthorization.Permissions(SupplyChainRole.SupplyChainManager);
        var warehouseOperator = SupplyChainAuthorization.Permissions(SupplyChainRole.WarehouseOperator);

        Assert.True(manager.Entity("Warehouse").CanWriteRelationship("inventory"));
        Assert.False(warehouseOperator.Find("Warehouse")?.CanWriteRelationship("inventory") ?? false);
        Assert.False(warehouseOperator.Find("Supplier")?.CanReadRelationship("incidents") ?? false);
        Assert.False(SupplyChainAuthorization.Permissions(SupplyChainRole.Analyst).Find("InventoryLot")?.CanReadField("Quarantined") ?? false);
        Assert.Throws<KeyNotFoundException>(() => manager.Entity("NoSuchEntity"));
    }

    [Fact]
    public void Role_permissions_agree_with_the_enforcing_policy_for_every_role_and_entity()
    {
        foreach (var role in Enum.GetValues<SupplyChainRole>())
        {
            var policy = SupplyChainAuthorization.Create("tenant-a", role);
            foreach (var entity in SupplyChainAuthorization.Permissions(role).Entities)
            {
                var id = EntityId.Create(entity.Entity);
                Assert.Equal(policy.CanAccessEntity(id), entity.CanRead);
                Assert.Equal(policy.CanWriteEntity(id), entity.CanWrite);
            }
        }
    }

    [Fact]
    public void Describing_an_undeclared_role_fails()
    {
        Assert.Throws<ArgumentException>(() => SupplyChainAuthorization.Model.DescribeRole("NoSuchRole"));
    }

    [Fact]
    public void The_claims_the_model_uses_are_declared_by_the_generated_authorization_model()
    {
        Assert.Equal("tenant_id", GeneratedSupplyChainAuthorizationDeclaration.Claims.TenantId);
        Assert.Equal("warehouse", GeneratedSupplyChainAuthorizationDeclaration.Claims.Warehouse);
        Assert.Equal("scope", GeneratedSupplyChainAuthorizationDeclaration.Claims.Scope);
        Assert.Equal("reason", GeneratedSupplyChainAuthorizationDeclaration.Claims.Reason);
        Assert.Equal("change_ticket", GeneratedSupplyChainAuthorizationDeclaration.Claims.ChangeTicket);

        var model = SupplyChainAuthorization.Model;

        Assert.Equal(["warehouse"], model.ScopeClaims);
        Assert.Equal(["scope"], model.ReadOnlyClaims);
        Assert.Equal(["change_ticket", "reason"], model.EvidenceClaims);
    }

    [Fact]
    public void The_claim_schema_validates_every_claim_the_model_acts_on_and_takes_its_evidence_keys_from_it()
    {
        var model = SupplyChainAuthorization.Model;
        var schema = SupplyChainAuthorizationConfiguration.ClientClaims;

        foreach (var claim in model.ScopeClaims.Concat(model.ReadOnlyClaims).Concat(model.EvidenceClaims))
            Assert.NotNull(schema.GetValidator(claim));
        Assert.True(model.EvidenceClaims.ToHashSet().SetEquals(schema.EvidenceKeysBoundByExpiry));
    }

    [Fact]
    public void The_actor_claim_names_of_the_model_are_reserved_so_a_client_cannot_assert_them()
    {
        foreach (var claim in SupplyChainAuthorization.Model.Claims)
        {
            var result = ClientClaimsValidator.Validate(
                new Dictionary<string, string> { [claim.ClaimName] = "tenant-b" }, DateTimeOffset.UtcNow, SupplyChainAuthorizationConfiguration.ClientClaims);

            Assert.True(result.IsSpoofingAttempt, claim.ClaimName);
            Assert.Empty(result.Accepted);
        }
    }

    [Fact]
    public void The_model_validates_claim_values_by_the_formats_declared_in_the_configuration()
    {
        var model = SupplyChainAuthorization.Model;

        Assert.Equal(new[] { 12, 13 }, Assert.IsType<int[]>(model.ValidateClaim("warehouse", "12, 13,12")!.Value));
        Assert.False(model.ValidateClaim("warehouse", "0")!.IsValid);
        Assert.False(model.ValidateClaim("warehouse", "-3")!.IsValid);
        Assert.False(model.ValidateClaim("warehouse", "12,not-an-id")!.IsValid);
        Assert.False(model.ValidateClaim("warehouse", string.Join(",", Enumerable.Range(1, 65)))!.IsValid);
        Assert.True(model.ValidateClaim("warehouse", string.Join(",", Enumerable.Range(1, 64)))!.IsValid);

        Assert.True(model.ValidateClaim("reason", "Quarterly cycle count discrepancy")!.IsValid);
        Assert.False(model.ValidateClaim("reason", "short")!.IsValid);
        Assert.True(model.ValidateClaim("change_ticket", "CHG-4821")!.IsValid);
        Assert.False(model.ValidateClaim("change_ticket", "CHG-12")!.IsValid);
        Assert.False(model.ValidateClaim("change_ticket", "CHG-4821\nx")!.IsValid);

        Assert.Null(model.ValidateClaim("not_a_model_claim", "x"));
    }

    [Fact]
    public void A_malformed_scope_claim_on_the_principal_denies_every_row_instead_of_being_compared_as_text()
    {
        var policy = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.Analyst,
            new Dictionary<string, string> { ["warehouse"] = "12,not-an-id" });

        Assert.True(Mentions(policy.GetPredicate(FoundgineAuthorizationModel.InventoryLot, AuthorizationOperation.Read),
            AuthorizationPredicateKind.Constant, value: "false"));
    }

    [Fact]
    public void Evidence_that_does_not_match_the_declared_format_does_not_supply_the_named_operation()
    {
        var lot = FoundgineAuthorizationModel.InventoryLot;
        var malformed = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager,
            new Dictionary<string, string> { ["reason"] = "short", ["change_ticket"] = "CHG-4821" });
        var valid = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager, ReconcileEvidence);

        Assert.False(malformed.GetEntityAccess(lot, AuthorizationOperation.Write, Reconcile).IsAllowed);
        Assert.True(valid.GetEntityAccess(lot, AuthorizationOperation.Write, Reconcile).IsAllowed);
    }
}
