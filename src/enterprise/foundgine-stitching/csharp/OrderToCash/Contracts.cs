namespace OrderToCash;

// Contract types: the shape of the entities of other domains that the composition refers to, as far as it refers to them.
// They are not the domains' own types (the CRM's are C#, the ERP's are Java JPA classes); they carry the member names and
// types a link or a fragment uses, so the compiler checks every selector. Each domain publishes the full vocabulary, and
// the orchestration's loader rejects any name here that the vocabulary does not have.
// Member types follow the domains' own: CRM ids are int, ERP ids are text, money is decimal.

public sealed class CrmCustomer
{
    public int Id { get; init; }
    public string Name { get; init; } = "";
}

public sealed class ErpCustomer
{
    public string ErpCustomerId { get; init; } = "";
    public int CrmCustomerId { get; init; }
    public string Name { get; init; } = "";
}

public sealed class ErpSalesOrder
{
    public string ErpOrderId { get; init; } = "";
    public string ErpCustomerId { get; init; } = "";
    public string Status { get; init; } = "";
    public decimal Total { get; init; }
}

public sealed class ErpShipment
{
    public string ErpShipmentId { get; init; } = "";
    public string ErpOrderId { get; init; } = "";
    public string Status { get; init; } = "";
    public string Carrier { get; init; } = "";
    public string TrackingNumber { get; init; } = "";
}

public sealed class ErpInvoice
{
    public string ErpInvoiceId { get; init; } = "";
    public string ErpOrderId { get; init; } = "";
    public string InvoiceNumber { get; init; } = "";
    public decimal Total { get; init; }
    public string Status { get; init; } = "";
    public DateTimeOffset? DueAt { get; init; }
}
