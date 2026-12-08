using System.Globalization;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Authorization.Claims;
using Foundgine.SupplyChain.Advanced.Authorization;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Central Supply Chain role grants and cross-entity authorization rules.</summary>
/// <remarks>
/// Entity-specific scope claims live beside their entity in its configuration file. This declaration
/// owns the shared authenticated actor binding, global read-only rule, role grants and named capabilities.
/// The generated authorization facade is derived from this configuration; extend it with overlays rather
/// than copying the generated policy factory.
/// </remarks>
public static partial class SupplyChainAuthorizationConfiguration
{
    // All Supply Chain-specific claim rules live alongside the fluent authorization declarations.
    // Lazy construction avoids compiling the model while its Configure method is still running.
    private static readonly Lazy<ClaimSchema> ClientClaimsSchema = new(BuildClientClaims);

    /// <summary>The validated client-claim contract derived from this fluent Supply Chain configuration.</summary>
    public static ClaimSchema ClientClaims => ClientClaimsSchema.Value;

    public static FoundgineModelBuilder ConfigureSupplyChainAuthorization(this FoundgineModelBuilder model)
    {
        model.Authorization<SupplyChainActor>(auth =>
        {
            auth.Claim(x => x.TenantId, "tenant_id");
            auth.ReadOnlyWhen("scope", "read-only");

            auth.Role(nameof(SupplyChainRole.Customer)).Read<Product>();

            auth.Role(nameof(SupplyChainRole.Analyst))
                .Read<Company>()
                .Read<BusinessUnit>()
                .Read<Warehouse>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Supplier>((actor, row) => actor.TenantId == row.TenantId)
                .Read<SupplierSite>()
                .Read<SupplierCertification>()
                .Read<Product>()
                .Read<ProductComponent>()
                .Read<PurchaseOrder>()
                .Read<PurchaseOrderLine>()
                .Read<Shipment>()
                .Read<InventoryLot>()
                .Read<CustomerOrder>()
                .Read<CustomerOrderLine>()
                .Read<InventoryMovement>()
                .Read<ProductionOutput>()
                .Read<ComplianceIncident>()
                .RelationshipRead<Supplier>("certifications")
                .RelationshipRead<Supplier>("incidents")
                .RelationshipRead<Supplier>("purchaseOrders")
                .RelationshipRead<Warehouse>("inventory")
                .RelationshipRead<Warehouse>("businessUnit")
                .Fields<InventoryLot>(f => f.Exclude(x => x.Quarantined));

            auth.Role(nameof(SupplyChainRole.WarehouseOperator))
                .Read<Company>()
                .Read<BusinessUnit>()
                .Read<Warehouse>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Supplier>((actor, row) => actor.TenantId == row.TenantId)
                .Read<SupplierSite>()
                .Read<SupplierCertification>()
                .Read<Product>()
                .Read<ProductComponent>()
                .Read<PurchaseOrder>()
                .Read<PurchaseOrderLine>()
                .Read<Shipment>()
                .Read<InventoryLot>()
                .Read<CustomerOrder>()
                .Read<CustomerOrderLine>()
                .Read<InventoryMovement>()
                .Read<ProductionOutput>()
                .Update<InventoryLot>()
                .RelationshipRead<Supplier>("certifications")
                .RelationshipRead<Supplier>("purchaseOrders")
                .RelationshipRead<Warehouse>("inventory")
                .RelationshipRead<Warehouse>("businessUnit")
                .Fields<Supplier>(f => f.Exclude(x => x.RiskScore))
                .FieldWrite<InventoryLot, decimal>(x => x.OnHand)
                .FieldWrite<InventoryLot, decimal>(x => x.Reserved);

            auth.Role(nameof(SupplyChainRole.SupplyChainManager))
                .Read<Company>()
                .Read<BusinessUnit>()
                .Read<Warehouse>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Supplier>((actor, row) => actor.TenantId == row.TenantId)
                .Read<SupplierSite>()
                .Read<SupplierCertification>()
                .Read<Product>()
                .Read<ProductComponent>()
                .Read<PurchaseOrder>()
                .Read<PurchaseOrderLine>()
                .Read<Shipment>()
                .Read<InventoryLot>()
                .Read<CustomerOrder>()
                .Read<CustomerOrderLine>()
                .Read<InventoryMovement>()
                .Read<ProductionOutput>()
                .Read<ComplianceIncident>()
                .Create<InventoryLot>()
                .Update<InventoryLot>()
                .Delete<InventoryLot>()
                .Update<Warehouse>()
                .Update<Supplier>()
                .Update<Product>()
                .Update<ProductComponent>()
                .Update<PurchaseOrder>()
                .Update<PurchaseOrderLine>()
                .Update<CustomerOrder>()
                .RelationshipRead<Supplier>("certifications")
                .RelationshipRead<Supplier>("incidents")
                .RelationshipRead<Supplier>("purchaseOrders")
                .RelationshipRead<Warehouse>("inventory")
                .RelationshipRead<Warehouse>("businessUnit")
                .FieldWrite<InventoryLot, decimal>(x => x.OnHand)
                .FieldWrite<InventoryLot, decimal>(x => x.Reserved)
                .RelationshipWrite<Warehouse>("businessUnit")
                .RelationshipWrite<Warehouse>("inventory")
                .RelationshipWrite<Supplier>("certifications")
                .RelationshipWrite<Supplier>("incidents")
                .RelationshipWrite<Supplier>("purchaseOrders")
                .RelationshipWrite<Product>("components")
                .RelationshipWrite<Product>("purchaseOrderLines")
                .RelationshipWrite<Product>("usedInComponents")
                .RelationshipWrite<ProductComponent>("componentProduct")
                .RelationshipWrite<PurchaseOrder>("lines")
                .RelationshipWrite<PurchaseOrder>("shipments")
                .RelationshipWrite<PurchaseOrder>("supplier")
                .RelationshipWrite<PurchaseOrderLine>("purchaseOrder")
                .RelationshipWrite<InventoryLot>("warehouse")
                .RelationshipWrite<CustomerOrder>("lines")
                .Capability<InventoryLot>("inventory.reconcile", c => c
                    .RequiresEvidenceFormat("reason", null, 8, 240)
                    .RequiresEvidenceFormat("change_ticket", @"^CHG-\d{4,}$"));
        });
        return model;
    }

    private static ClaimSchema BuildClientClaims()
    {
        var authorization = SupplyChainAuthorization.Model;
        return new ClaimSchemaBuilder("SupplyChain")
            .ReserveIdentity(authorization.Claims.Select(claim => claim.ClaimName).ToArray())
            .ReserveIdentity("role", "tenant", "tenantid", "actor", "isadmin", "admin", "permissions", "capabilities", "scopes")
            .MarkHostile("isadmin", "admin", "permissions", "capabilities", "scopes")
            .Validate(new DelegateClaimValidator<string>(
                GeneratedSupplyChainAuthorizationDeclaration.Claims.Scope,
                value => value is "read-only" or "full"
                    ? (true, null, value)
                    : (false, "Must be 'read-only' or 'full'.", null)))
            .Validate(new DelegateClaimValidator<int>(
                "max_rows",
                value => int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out var maxRows) && maxRows is > 0 and <= 10_000
                    ? (true, null, maxRows)
                    : (false, "Must be a positive integer no greater than 10,000.", 0)))
            .Validate(new DelegateClaimValidator<DateTimeOffset>(
                "not_after",
                value => DateTimeOffset.TryParse(value, CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var notAfter)
                    ? (true, null, notAfter)
                    : (false, "Must be a valid ISO-8601 timestamp.", default)))
            .ValidateModelClaims(authorization)
            .BindEvidenceToExpiry("not_after", TimeSpan.FromDays(7), authorization.EvidenceClaims)
            .Build();
    }
}
