using Crm.Api.Application;
using Crm.Api.Domain;
using Foundgine.SupplyChain.Advanced.Semantics;
using Foundgine.Workflow.Compilation;
using SC = Foundgine.SupplyChain.Advanced.Domain;

// dotnet run --project foundgine/tools/GenerateWorkflowMetadata -- <output root> [--check]
// Writes <output root>/foundgine/generated/*.g.cs and *.workflow-model.v1.json from the YAML-backed Foundgine models; --check fails when a committed file differs (drift).
var root = args.FirstOrDefault(a => !a.StartsWith("--", StringComparison.Ordinal)) ?? Directory.GetCurrentDirectory();
var check = args.Contains("--check");

// CRM: one domain, the identity of the Temporal activities. Entities the role may not read are listed as not readable.
var crm = new CompiledWorkflowMetadata(
    [WorkflowMetadataCompiler.CompileDomain(new CrmModel(), "crm", "crm", "TenantId", CrmRoles.Orchestrator)], []);

// Supply chain: one configuration owned by three domains. Relationships across owners become links.
var topology = new DomainTopology()
    .Domain("inventory", "inventory", "TenantId",
        typeof(SC.Company), typeof(SC.BusinessUnit), typeof(SC.Warehouse), typeof(SC.InventoryLot), typeof(SC.InventoryMovement),
        typeof(SC.Product), typeof(SC.ProductComponent), typeof(SC.ProductionOutput))
    .Domain("procurement", "procurement", "TenantId",
        typeof(SC.Supplier), typeof(SC.SupplierSite), typeof(SC.SupplierCertification), typeof(SC.ComplianceIncident))
    .Domain("erp", "erp", "TenantId",
        typeof(SC.PurchaseOrder), typeof(SC.PurchaseOrderLine), typeof(SC.CustomerOrder), typeof(SC.CustomerOrderLine), typeof(SC.Shipment));
var supplyChain = WorkflowMetadataCompiler.Compile(new SupplyChainModel(), topology, "Analyst");

var outputs = new (string Path, string Source)[]
{
    ("foundgine/generated/CrmWorkflowMetadata.g.cs", WorkflowMetadataEmitter.Emit("CrmWorkflowMetadata", crm)),
    ("foundgine/generated/SupplyChainWorkflowMetadata.g.cs", WorkflowMetadataEmitter.Emit("SupplyChainWorkflowMetadata", supplyChain)),
    // The same metadata as foundgine.workflow-model.v1 documents; the Java library (foundgine-workflow) reads these.
    ("foundgine/generated/crm.workflow-model.v1.json", WorkflowMetadataEmitter.EmitJson(crm)),
    ("foundgine/generated/supply-chain.workflow-model.v1.json", WorkflowMetadataEmitter.EmitJson(supplyChain)),
};

var drift = 0;
foreach (var (path, source) in outputs)
{
    var full = Path.Combine(root, path);
    if (check)
    {
        var current = File.Exists(full) ? File.ReadAllText(full).Replace("\r\n", "\n") : null;
        if (current == source) Console.WriteLine("ok    " + path);
        else { Console.WriteLine("DRIFT " + path); drift++; }
    }
    else
    {
        Directory.CreateDirectory(Path.GetDirectoryName(full)!);
        File.WriteAllText(full, source, new System.Text.UTF8Encoding(false));
        Console.WriteLine("wrote " + path);
    }
}
return drift == 0 ? 0 : 1;
