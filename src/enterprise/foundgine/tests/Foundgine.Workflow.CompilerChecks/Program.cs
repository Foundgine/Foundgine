using Foundgine.SupplyChain.Advanced.Semantics;
using Foundgine.Workflow;
using Foundgine.Workflow.Compilation;
using Foundgine.Core.Semantic.Metadata;
using SC = Foundgine.SupplyChain.Advanced.Domain;

// The workflow compiler against the YAML-backed Foundgine Supply Chain model.
var failed = 0;
void Check(string name, bool ok) { Console.WriteLine((ok ? "ok    " : "FAIL  ") + name); if (!ok) failed++; }

DomainTopology Topology() => new DomainTopology()
    .Domain("inventory", "inventory", "TenantId", typeof(SC.Company), typeof(SC.BusinessUnit), typeof(SC.Warehouse), typeof(SC.InventoryLot),
        typeof(SC.InventoryMovement), typeof(SC.Product), typeof(SC.ProductComponent), typeof(SC.ProductionOutput))
    .Domain("procurement", "procurement", "TenantId", typeof(SC.Supplier), typeof(SC.SupplierSite), typeof(SC.SupplierCertification), typeof(SC.ComplianceIncident))
    .Domain("erp", "erp", "TenantId", typeof(SC.PurchaseOrder), typeof(SC.PurchaseOrderLine), typeof(SC.CustomerOrder), typeof(SC.CustomerOrderLine), typeof(SC.Shipment));

var yamlRegistry = new SupplyChainModel().Build();
Check("enterprise Supply Chain YAML integration metadata is registered",
    yamlRegistry.TryGetIntegrationMetadata("SupplyChainAdvanced", "3.4.7", out var yamlIntegration)
    && yamlIntegration.DatabaseSources.Count == 17);
var yamlSemantic = SemanticModelDiscovery.FromMetadata(yamlRegistry).Build();
Check("enterprise Supply Chain YAML aliases and relationships compose",
    yamlSemantic.Entities.Single(entity => entity.Name == "Supplier").EffectiveAliases
        .Any(alias => alias.Name == "Vendor" && alias.Weight == 95)
    && yamlSemantic.Entities.Single(entity => entity.Name == "Product").Relationships
        .Any(relationship => relationship.Name == "components"));

var analyst = WorkflowMetadataCompiler.Compile(new SupplyChainModel(), Topology(), "Analyst");
WorkflowEntity Entity(CompiledWorkflowMetadata c, string domain, string name) =>
    c.Domains.Single(d => d.Domain == domain).Entities.Single(e => e.Name == name);

Check("YAML join-key properties become workflow links",
    analyst.Links.Any(l => l.Name == "supplier" && l.FromField == "SupplierId" && l.ToField == "Id"));
Check("cross-owner relationships become links",
    analyst.Links.Any(l => l.Name == "purchaseOrderLines" && l.FromDomain == "inventory" && l.ToDomain == "erp")
    && analyst.Links.Any(l => l.Name == "supplier" && l.FromDomain == "erp" && l.ToDomain == "procurement")
    && analyst.Links.Any(l => l.Name == "purchaseOrders" && l.FromDomain == "procurement" && l.ToDomain == "erp"));
Check("same-owner relationship stays local",
    Entity(analyst, "inventory", "Warehouse").Relationships.Any(r => r.Name == "inventory" && r.Cardinality == Cardinality.Many));
Check("claim scope recorded", Entity(analyst, "inventory", "Warehouse").Scopes.Any(s => s.Claim == "warehouse" && s.Field == "Id"));
Check("excluded field is internal, not readable",
    Entity(analyst, "inventory", "InventoryLot") is var lot && lot.InternalFields.Contains("Quarantined") && !lot.Fields.Contains("Quarantined"));
Check("compiled metadata composes", WorkflowModel.Compose(analyst.Domains, analyst.Links).Domains.Count == 3);

var customer = WorkflowMetadataCompiler.Compile(new SupplyChainModel(), Topology(), "Customer");
Check("a role sees only what it is granted",
    Entity(customer, "inventory", "Product").Readable && !Entity(customer, "inventory", "Warehouse").Readable
    && Entity(customer, "inventory", "Warehouse").Fields.Count == 0);
Check("no link to an entity the role cannot read", customer.Links.Count == 0);

Check("emitter is deterministic",
    WorkflowMetadataEmitter.Emit("X", analyst) == WorkflowMetadataEmitter.Emit("X", WorkflowMetadataCompiler.Compile(new SupplyChainModel(), Topology(), "Analyst")));

try
{
    WorkflowMetadataCompiler.Compile(new SupplyChainModel(), new DomainTopology().Domain("only", "only", "TenantId", typeof(SC.Warehouse)), "Analyst");
    Check("entities without an owner are rejected", false);
}
catch (StitchingException) { Check("entities without an owner are rejected", true); }

Console.WriteLine(failed == 0 ? "CHECKS-OK" : $"{failed} FAILED");
return failed;
