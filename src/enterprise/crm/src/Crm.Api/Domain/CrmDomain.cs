using Crm.Api.Application;
using Crm.Api.Infrastructure;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.Runtime;
using Foundgine.Runtime.Authorization;
using Microsoft.EntityFrameworkCore;

namespace Crm.Api.Domain;

/// <summary>Foundgine capability for the CRM: model, EF provider on SQL Server and the application services.</summary>
public sealed class CrmDomain : IFoundgineCapability
{
    public const string ConnectionStringName = "CrmConnectionString";
    /// <summary>The compose `crm-db` SQL Server (./start.sh). The database is created by the first migration run.</summary>
    public const string DevConnectionString =
        "Server=localhost,1433;Database=crm;User Id=sa;Password=Crm_dev_pw1!;TrustServerCertificate=True";

    public static void Configure(FoundgineCapabilityContext context)
    {
        context.Options.UseMetadata(CrmSemantics.Metadata);
        // Host (HTTP) policy: tenant and capability checks happen in the application services. Each other integration has its
        // own policy built from the same fluent model (see CrmIntegrationPolicies, e.g. Temporal).
        context.Options.AuthorizationPolicy ??= new AllowAllSemanticAuthorizationPolicy();

        context.Services.AddFoundgineEf(
            CrmSemantics.Metadata,
            (sp, o) => o.UseCrmSqlServer(
                sp.GetRequiredService<IConfiguration>()[ConnectionStringName]
                ?? Environment.GetEnvironmentVariable(ConnectionStringName)
                ?? throw new InvalidOperationException($"{ConnectionStringName} is required.")),
            CrmEf.ConfigureModel);

        // SemanticAuthorizer, ISemanticAuthorizer and Planner are registered by AddFoundgine itself.
        context.Services.AddScoped<CustomerService>();
        context.Services.AddScoped<ContactService>();
        context.Services.AddScoped<OpportunityService>();
        context.Services.AddScoped<QuoteService>();
    }
}

public static class CrmDomainExtensions
{
    public static FoundgineOptions UseCrmDomain(this FoundgineOptions options) => options.Enable<CrmDomain>();
}
