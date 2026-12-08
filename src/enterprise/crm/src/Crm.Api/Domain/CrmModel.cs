using Foundgine.Core.Semantic.Configuration;

namespace Crm.Api.Domain;

/// <summary>
/// The whole Foundgine declaration of the CRM, inline. Three things are stated; the rest is convention:
/// <list type="number">
///   <item>which models relate to which (<c>Semantic</c>),</item>
///   <item>the table and column names (<c>Persistence</c>),</item>
///   <item>that each class is also its own storage type (<c>IdentityMap</c>).</item>
/// </list>
/// The read boundary of the orchestration (open intents) is declared in <see cref="CrmAuthorizationConfiguration"/>.
/// Keys are the mapped <c>Id</c> members, entity names are the type names, and foreign keys are found by name
/// (<c>Contact.CustomerId</c>, <c>QuoteLine.QuoteId</c>, ...). Only the two keys whose names do not follow the
/// convention are declared as connections. EF-only storage (lengths, constraints, indexes, foreign keys, the EF-only
/// entities) is in <see cref="CrmStorage"/>; both feed one <c>FoundgineDbContext</c>.
/// <code>MetadataRegistry registry = new CrmModel().Build();</code>
/// </summary>
public sealed class CrmModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        // Relationships are declared once, on the navigation.
        model.Semantic<Customer>(s =>
        {
            s.ToEntity("Customer").HasAlias("Account", 90).HasAlias("Client", 85);
            s.HasRelationship(x => x.Contacts).To<Contact>();
            s.HasRelationship(x => x.Opportunities).To<Opportunity>();
            s.HasRelationship(x => x.Quotes).To<Quote>();
            s.HasRelationship(x => x.Returns).To<ReturnRequest>();
            s.HasRelationship(x => x.IntegrationMappings).To<CustomerIntegrationMapping>();
        });
        model.Semantic<Opportunity>(s => s.HasRelationship(x => x.Quotes).To<Quote>());
        model.Semantic<Quote>(s =>
        {
            s.HasRelationship(x => x.Lines).To<QuoteLine>();
            s.HasRelationship(x => x.Returns).To<ReturnRequest>();
        });
        model.Semantic<ReturnRequest>(s => s.HasRelationship(x => x.Lines).To<ReturnRequestLine>());

        // Storage names. The key is the mapped Id member, so HasKey is only needed for the mapping table.
        model.Persistence<Customer>(p =>
        {
            p.ToTable("customers");
            p.Property(x => x.Id).HasColumnName("customer_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.Kind).HasColumnName("kind");
            p.Property(x => x.Name).HasColumnName("name");
            p.Property(x => x.Email).HasColumnName("email");
            p.Property(x => x.Phone).HasColumnName("phone");
            p.Property(x => x.Status).HasColumnName("status");
            p.Property(x => x.CreatedAt).HasColumnName("created_at");
            p.Property(x => x.CreatedBy).HasColumnName("created_by");
            p.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            p.Property(x => x.UpdatedBy).HasColumnName("updated_by");
            p.HasIndex(x => x.TenantId);
        });
        model.Persistence<Contact>(p =>
        {
            p.ToTable("contacts");
            p.Property(x => x.Id).HasColumnName("contact_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.CustomerId).HasColumnName("customer_id");
            p.Property(x => x.FirstName).HasColumnName("first_name");
            p.Property(x => x.LastName).HasColumnName("last_name");
            p.Property(x => x.Email).HasColumnName("email");
            p.Property(x => x.Phone).HasColumnName("phone");
            p.Property(x => x.IsPrimary).HasColumnName("is_primary");
            p.Property(x => x.CreatedAt).HasColumnName("created_at");
            p.Property(x => x.CreatedBy).HasColumnName("created_by");
            p.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            p.Property(x => x.UpdatedBy).HasColumnName("updated_by");
            p.HasIndex(x => x.CustomerId);
        });
        model.Persistence<Opportunity>(p =>
        {
            p.ToTable("opportunities");
            p.Property(x => x.Id).HasColumnName("opportunity_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.CustomerId).HasColumnName("customer_id");
            p.Property(x => x.Name).HasColumnName("name");
            p.Property(x => x.Stage).HasColumnName("stage");
            p.Property(x => x.Amount).HasColumnName("amount");
            p.Property(x => x.CreatedAt).HasColumnName("created_at");
            p.Property(x => x.CreatedBy).HasColumnName("created_by");
            p.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            p.Property(x => x.UpdatedBy).HasColumnName("updated_by");
            p.HasIndex(x => x.CustomerId);
        });
        model.Persistence<Quote>(p =>
        {
            p.ToTable("quotes");
            p.Property(x => x.Id).HasColumnName("quote_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.OpportunityId).HasColumnName("opportunity_id");
            p.Property(x => x.CustomerId).HasColumnName("customer_id");
            p.Property(x => x.Status).HasColumnName("status");
            p.Property(x => x.Total).HasColumnName("total");
            p.Property(x => x.SubmittedBy).HasColumnName("submitted_by");
            p.Property(x => x.DecidedBy).HasColumnName("decided_by");
            p.Property(x => x.ErpOrderId).HasColumnName("erp_order_id");
            p.Property(x => x.OrderFailureReason).HasColumnName("order_failure_reason");
            p.Property(x => x.CreatedAt).HasColumnName("created_at");
            p.Property(x => x.CreatedBy).HasColumnName("created_by");
            p.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            p.Property(x => x.UpdatedBy).HasColumnName("updated_by");
            p.HasIndex(x => x.CustomerId);
        });
        model.Persistence<QuoteLine>(p =>
        {
            p.ToTable("quote_lines");
            p.Property(x => x.Id).HasColumnName("quote_line_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.QuoteId).HasColumnName("quote_id");
            p.Property(x => x.Sku).HasColumnName("sku");
            p.Property(x => x.Description).HasColumnName("description");
            p.Property(x => x.Quantity).HasColumnName("quantity");
            p.Property(x => x.UnitPrice).HasColumnName("unit_price");
            p.HasIndex(x => x.QuoteId);
        });
        model.Persistence<CustomerIntegrationMapping>(p =>
        {
            p.ToTable("customer_integration_mappings").HasKey(x => x.CrmCustomerId);
            p.Property(x => x.CrmCustomerId).HasColumnName("crm_customer_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.ErpCustomerId).HasColumnName("erp_customer_id");
            p.Property(x => x.Status).HasColumnName("status");
            p.Property(x => x.Attempt).HasColumnName("attempt");
            p.Property(x => x.LastError).HasColumnName("last_error");
            p.Property(x => x.CreatedAt).HasColumnName("created_at");
            p.Property(x => x.UpdatedAt).HasColumnName("updated_at");
        });
        model.Persistence<ReturnRequest>(p =>
        {
            p.ToTable("return_requests");
            p.Property(x => x.Id).HasColumnName("return_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.QuoteId).HasColumnName("quote_id");
            p.Property(x => x.CustomerId).HasColumnName("customer_id");
            p.Property(x => x.Status).HasColumnName("status");
            p.Property(x => x.Reason).HasColumnName("reason");
            p.Property(x => x.ErpReturnId).HasColumnName("erp_return_id");
            p.Property(x => x.DecisionNote).HasColumnName("decision_note");
            p.Property(x => x.RequestedBy).HasColumnName("requested_by");
            p.Property(x => x.CreatedAt).HasColumnName("created_at");
            p.Property(x => x.UpdatedAt).HasColumnName("updated_at");
            p.HasIndex(x => x.QuoteId);
        });
        model.Persistence<ReturnRequestLine>(p =>
        {
            p.ToTable("return_request_lines");
            p.Property(x => x.Id).HasColumnName("return_line_id");
            p.Property(x => x.TenantId).HasColumnName("tenant_id");
            p.Property(x => x.ReturnId).HasColumnName("return_id");
            p.Property(x => x.Sku).HasColumnName("sku");
            p.Property(x => x.Quantity).HasColumnName("quantity");
            p.HasIndex(x => x.ReturnId);
        });

        // Model == storage type: every member maps to the member of the same name.
        model.IdentityMap<Customer>()
             .IdentityMap<Contact>()
             .IdentityMap<Opportunity>()
             .IdentityMap<Quote>()
             .IdentityMap<QuoteLine>()
             .IdentityMap<CustomerIntegrationMapping>()
             .IdentityMap<ReturnRequest>()
             .IdentityMap<ReturnRequestLine>();

        // Foreign keys are found by name (<Source>Id), except these two.
        model.Connection(connections =>
        {
            connections.HasRelationship<Customer, CustomerIntegrationMapping>()
                .Using<Customer, CustomerIntegrationMapping>().HasForeignKey(m => m.CrmCustomerId).References(c => c.Id);

            connections.HasRelationship<ReturnRequest, ReturnRequestLine>()
                .Using<ReturnRequest, ReturnRequestLine>().HasForeignKey(l => l.ReturnId).References(r => r.Id);
        });

        // Role grants of the orchestration (fluent authorization); the open-intent field boundary derives from them.
        model.ConfigureCrmAuthorization();
    }
}
