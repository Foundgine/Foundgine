using Foundgine.Workflow;
using OrderToCash.Workflow;

// The order-to-cash plan run against fake CRM and ERP domains (needs foundgine/generated/CrmWorkflowMetadata.g.cs).
var failed = 0;
void Check(string name, bool ok) { Console.WriteLine((ok ? "ok    " : "FAIL  ") + name); if (!ok) failed++; }

var model = OrderToCashWorkflowModel.Create();
var graph = OrderToCashWorkflowModel.CustomerFulfilment(model, 7);
Check("five reads: customer, erp customer, orders, shipments, invoices", graph.Nodes.Count == 5);

// What each fake domain holds, one row per entity.
Dictionary<string, object?> Row(params (string, object?)[] kv) => kv.ToDictionary(x => x.Item1, x => x.Item2);
IReadOnlyList<IReadOnlyDictionary<string, object?>> Answer(DomainRead r) => (r.Domain, r.Entity) switch
{
    ("crm", "Customer") => [Row(("Id", 7), ("Name", "Ada"))],
    ("erp", "Customer") => [Row(("CrmCustomerId", 7L), ("ErpCustomerId", 9), ("Name", "Ada"))],
    ("erp", "SalesOrder") => [Row(("ErpCustomerId", 9L), ("ErpOrderId", 100), ("Status", "Open"), ("Total", 5.5m))],
    ("erp", "Shipment") => [Row(("ErpOrderId", 100L), ("Status", "Shipped"), ("Carrier", "X"), ("TrackingNumber", "T1"))],
    ("erp", "Invoice") => [Row(("ErpOrderId", 100L), ("InvoiceNumber", "I1"), ("Total", 5.5m), ("Status", "Issued"))],
    _ => []
};

var session = new StitchSession(model, graph);
var sent = new List<DomainRead>();
while (!session.IsComplete)
{
    var wave = session.Next();
    if (wave.Count == 0) { Check("a wave is always ready", false); break; }
    foreach (var read in wave) { sent.Add(read); session.Accept(read, new(read.NodeId, Answer(read))); }
}

var orders = sent.Single(r => r.Entity == "SalesOrder");
Check("orders read is filtered by the ERP customer, status and take", orders.Take == 50
    && orders.Where.Any(w => w.Key == "ErpCustomerId" && Equals(w.Value, 9))
    && orders.Where.Any(w => w.Key == "Status" && Equals(w.Value, "Open")));
Check("intent uses the read grammar", sent.All(r => r.ToIntent().ContainsKey("read") && r.ToIntent().ContainsKey("select") && r.ToIntent().ContainsKey("take")));
Check("shipments and invoices are one wave after orders", sent.FindIndex(r => r.Entity == "Shipment") > sent.FindIndex(r => r.Entity == "SalesOrder")
    && sent.FindIndex(r => r.Entity == "Invoice") > sent.FindIndex(r => r.Entity == "SalesOrder"));

var result = session.Result();
var erp = ((object[])result.Rows[0]["erpCustomer"]!)[0] as IReadOnlyDictionary<string, object?>;
var order = ((object[])erp!["orders"]!)[0] as IReadOnlyDictionary<string, object?>;
Check("customer to order to shipment and invoice", ((object[])order!["shipments"]!).Length == 1 && ((object[])order["invoices"]!).Length == 1);
Check("nothing truncated", result.Truncated.Count == 0);

Console.WriteLine(failed == 0 ? "CHECKS-OK" : $"{failed} FAILED");
return failed;
