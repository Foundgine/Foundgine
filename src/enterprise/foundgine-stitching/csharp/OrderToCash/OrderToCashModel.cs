using Foundgine.Stitching;

namespace OrderToCash;

/// <summary>
/// The whole stitching declaration of the order-to-cash composition, inline: which domains take part, which fields link
/// their entities, and the one concept read across them. The orchestration loads the result as
/// <c>contracts/semantic/composition.v1.json</c>; it states no entity, field or value of its own.
/// <code>StitchingModel composition = new OrderToCashModel().Build();   // composition.ToJson()</code>
/// </summary>
public sealed class OrderToCashModel : FoundgineModel<StitchingConfiguration>
{
    public override void Configure(FoundgineModelRegistrar<StitchingConfiguration> model)
    {
        model.Note("Orchestration-owned. References only: no entity, field or value is defined here. "
                   + "scripts/semantic-vocabulary.py fails when any reference is missing from the generated CRM/ERP vocabularies.");

        // Domains: name, Temporal task queue, published vocabulary, and the entities the composition refers to.
        model.Domain("crm", "crm", "crm.vocabulary.v1.json", d => d
            .Semantic<CrmCustomer>(s => s.ToEntity("Customer")));
        model.Domain("erp", "erp", "erp.vocabulary.v1.json", d => d
            .Semantic<ErpCustomer>(s => s.ToEntity("Customer"))
            .Semantic<ErpSalesOrder>(s => s.ToEntity("SalesOrder"))
            .Semantic<ErpShipment>(s => s.ToEntity("Shipment"))
            .Semantic<ErpInvoice>(s => s.ToEntity("Invoice")));

        // Links: the foreign keys that realise a relationship between entities, across or inside a domain.
        model.Connection(c =>
        {
            c.HasRelationship<CrmCustomer, ErpCustomer>("crm-customer-to-erp-customer")
                .Using<CrmCustomer, ErpCustomer>()
                .HasForeignKey(x => x.CrmCustomerId)
                .References(x => x.Id);

            c.HasRelationship<ErpCustomer, ErpSalesOrder>("erp-customer-to-order")
                .Using<ErpCustomer, ErpSalesOrder>()
                .HasForeignKey(x => x.ErpCustomerId)
                .References(x => x.ErpCustomerId);

            c.HasRelationship<ErpSalesOrder, ErpShipment>("order-to-shipment")
                .Using<ErpSalesOrder, ErpShipment>()
                .HasForeignKey(x => x.ErpOrderId)
                .References(x => x.ErpOrderId);

            c.HasRelationship<ErpSalesOrder, ErpInvoice>("order-to-invoice")
                .Using<ErpSalesOrder, ErpInvoice>()
                .HasForeignKey(x => x.ErpOrderId)
                .References(x => x.ErpOrderId);
        });

        // Concepts: a named question answered by ordered, linked reads.
        model.Concept("customer-order-fulfilment", c => c
            .Note("Returns at most 50 open orders. Invoice rows are issued invoice facts; outstanding balances and overdue state are not calculated.")
            .Subject<CrmCustomer>(x => x.Name, selectedBy: x => x.Id)
            .Anchor<ErpSalesOrder>()
            .Anchor<ErpShipment>(x => x.TrackingNumber)
            .Fragment("crm-customer", f => f
                .Reads<CrmCustomer>(x => x.Id, x => x.Name)
                .Take(2))
            .Fragment("erp-customer", f => f
                .Reads<ErpCustomer>(x => x.ErpCustomerId, x => x.CrmCustomerId, x => x.Name)
                .After("crm-customer").Link("crm-customer-to-erp-customer").Bind(FragmentBind.Single)
                .Take(1))
            .Fragment("erp-orders", f => f
                .Reads<ErpSalesOrder>(x => x.ErpOrderId, x => x.Status, x => x.Total)
                .After("erp-customer").Link("erp-customer-to-order").Bind(FragmentBind.First)
                .Where<ErpSalesOrder>(x => x.Status, "Open")
                .Take(50))
            .Fragment("erp-shipments", f => f
                .Reads<ErpShipment>(x => x.ErpShipmentId, x => x.ErpOrderId, x => x.Status, x => x.Carrier, x => x.TrackingNumber)
                .After("erp-orders").Link("order-to-shipment").Bind(FragmentBind.Map))
            .Fragment("erp-invoices", f => f
                .Reads<ErpInvoice>(x => x.ErpInvoiceId, x => x.ErpOrderId, x => x.InvoiceNumber, x => x.Total, x => x.Status, x => x.DueAt)
                .After("erp-orders").Link("order-to-invoice").Bind(FragmentBind.Map)));
    }
}
