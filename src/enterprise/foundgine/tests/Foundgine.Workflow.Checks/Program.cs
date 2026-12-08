using Foundgine.Workflow;

// In-memory model: crm.Customer -> erp.Customer -> erp.SalesOrder. No framework, no network; fake domains answer.
var failed = 0;
void Check(string name, bool ok) { Console.WriteLine((ok ? "ok    " : "FAIL  ") + name); if (!ok) failed++; }
void Throws(string name, Action act) { try { act(); Check(name, false); } catch (StitchingException) { Check(name, true); } }

WorkflowEntity E(string name, string key, params string[] fields) => new(name, true, key, fields, [], [], [], []);
var model = WorkflowModel.Compose(
[
    new("crm", "crm", "TenantId", [E("Customer", "Id", "Id", "Name", "TenantId")]),
    new("erp", "erp", "TenantId", [E("Customer", "ErpCustomerId", "ErpCustomerId", "CrmCustomerId", "Name", "TenantId"),
                                   E("SalesOrder", "ErpOrderId", "ErpOrderId", "ErpCustomerId", "Status", "Total")])
],
[
    new("erpCustomer", "crm", "Customer", "Id", "erp", "Customer", "CrmCustomerId", Cardinality.One),
    new("orders", "erp", "Customer", "ErpCustomerId", "erp", "SalesOrder", "ErpCustomerId", Cardinality.Many)
]);

var graph = model.From("crm", "Customer").Select("Name").Where("Id", 7)
    .Include("erpCustomer").Select("Name").ThenInclude("orders").Select("Status").Take(50)
    .Build();
Check("three reads", graph.Nodes.Count == 3);
Check("join fields added", graph.Nodes[1].Select.Contains("CrmCustomerId") && graph.Nodes[2].Select.Contains("ErpCustomerId"));

var session = new StitchSession(model, graph);
var first = session.Next();
Check("only the root first", first.Count == 1 && first[0].NodeId == "n0");
session.Accept(first[0], new("n0", [new Dictionary<string, object?> { ["Id"] = 7, ["Name"] = "Ada" }]));
var second = session.Next();
Check("child filters by parent key", second.Count == 1 && second[0].Where.Any(w => w.Key == "CrmCustomerId" && Equals(w.Value, 7)));
session.Accept(second[0], new("n1", [new Dictionary<string, object?> { ["CrmCustomerId"] = 7L, ["ErpCustomerId"] = 9, ["Name"] = "Ada" }]));
var third = session.Next();
session.Accept(third[0], new("n2", [new Dictionary<string, object?> { ["ErpCustomerId"] = 9L, ["ErpOrderId"] = 1, ["Status"] = "Open" }]));
var result = session.Result();
var erpCustomer = ((object[])result.Rows[0]["erpCustomer"]!)[0] as IReadOnlyDictionary<string, object?>;
var orders = (object[])erpCustomer!["orders"]!;
Check("orders joined across int and long keys", orders.Length == 1);
Check("nothing truncated", result.Truncated.Count == 0);

Throws("unknown field rejected", () => model.From("crm", "Customer").Select("Nope").Build());
Throws("tenant filter rejected", () => model.From("crm", "Customer").Where("TenantId", "t1").Build());
Throws("unknown link rejected", () => model.From("crm", "Customer").Include("nope"));
Throws("missing row field rejected", () =>
{
    var s = new StitchSession(model, model.From("crm", "Customer").Select("Name").Build());
    var r = s.Next()[0];
    s.Accept(r, new("n0", [new Dictionary<string, object?> { ["Id"] = 1 }]));
});

Console.WriteLine(failed == 0 ? "CHECKS-OK" : $"{failed} FAILED");
return failed;
