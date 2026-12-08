using Foundgine.Generated;
using Foundgine.Workflow;

namespace OrderToCash.Workflow;

/// <summary>
/// CRM (compiled from CrmModel) plus ERP (its published vocabulary), joined by four links. Only the links are written
/// here: entities, fields, keys and the readable boundary come from each domain's own configuration.
/// </summary>
public static class OrderToCashWorkflowModel
{
    public static WorkflowModel Create() => Create(ErpVocabulary());

    public static WorkflowModel Create(string erpVocabularyJson) => WorkflowModel.Compose(
        [CrmWorkflowMetadata.Domains.Single(d => d.Domain == "crm"), VocabularyContract.Read(erpVocabularyJson, "erp")],
        [
            new("erpCustomer", "crm", "Customer", "Id", "erp", "Customer", "CrmCustomerId", Cardinality.One),
            new("orders", "erp", "Customer", "ErpCustomerId", "erp", "SalesOrder", "ErpCustomerId", Cardinality.Many),
            new("shipments", "erp", "SalesOrder", "ErpOrderId", "erp", "Shipment", "ErpOrderId", Cardinality.Many),
            new("invoices", "erp", "SalesOrder", "ErpOrderId", "erp", "Invoice", "ErpOrderId", Cardinality.Many)
        ]);

    /// <summary>The customer-order-fulfilment question as a plan: customer, its ERP customer, open orders with shipments and invoices.</summary>
    public static ExecutionGraph CustomerFulfilment(WorkflowModel model, int customerId) => model
        .From("crm", "Customer").Select("Name").Where("Id", customerId).Take(2)
        .Include("erpCustomer").Select("Name")
        .ThenInclude("orders").Select("Status", "Total").Where("Status", "Open").Take(50)
        .ThenInclude("shipments").Select("Status", "Carrier", "TrackingNumber")
        .Include("erpCustomer").ThenInclude("orders").ThenInclude("invoices").Select("InvoiceNumber", "Total", "Status")
        .Build();

    private static string ErpVocabulary()
    {
        using var stream = typeof(OrderToCashWorkflowModel).Assembly.GetManifestResourceStream("erp.vocabulary.v1.json")
                           ?? throw new StitchingException("The ERP vocabulary is not embedded.");
        using var reader = new StreamReader(stream);
        return reader.ReadToEnd();
    }
}
