using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Crm.Api.Application;

namespace Crm.Api.Domain;

/// <summary>Trusted actor data projected from the authenticated host identity (the <c>tenant_id</c> claim).</summary>
public sealed record CrmActor(string TenantId);

/// <summary>
/// Fluent authorization of the CRM, declared the way the Foundgine Supply Chain Advanced sample declares its own
/// (<c>Authorization&lt;TActor&gt;</c>, role grants with a tenant row predicate, per-role field exclusions).
/// </summary>
/// <remarks>
/// Today it declares one role: <see cref="CrmRoles.Orchestrator"/>, the identity of the Temporal activities. Its grants are
/// the whole boundary of an open-intent read: which entities, which fields. <c>CrmOpenIntentBoundary</c> derives the
/// readable fields from this declaration, so the boundary is no longer a second list kept next to the model. The audit
/// members (<c>CreatedBy</c>, <c>UpdatedBy</c>, <c>SubmittedBy</c>, <c>DecidedBy</c>) are excluded; <c>TenantId</c> stays
/// readable (it is selectable, never filterable: the reader adds the tenant condition itself).
/// The HTTP roles (<c>crm-sales</c>, <c>crm-support</c>, ...) are still enforced by ASP.NET policies and the application
/// services; the host policy is still allow-all. Reads only: writes stay in the application services.
/// </remarks>
public static class CrmAuthorizationConfiguration
{
    public static FoundgineModelBuilder ConfigureCrmAuthorization(this FoundgineModelBuilder model)
    {
        model.Authorization<CrmActor>(auth =>
        {
            auth.Claim(x => x.TenantId, "tenant_id");

            auth.Role(CrmRoles.Orchestrator)
                .Read<Customer>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Contact>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Opportunity>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Quote>((actor, row) => actor.TenantId == row.TenantId)
                .Read<QuoteLine>((actor, row) => actor.TenantId == row.TenantId)
                .Fields<Customer>(f => f.Exclude(x => x.CreatedBy, x => x.UpdatedBy))
                .Fields<Contact>(f => f.Exclude(x => x.CreatedBy, x => x.UpdatedBy))
                .Fields<Opportunity>(f => f.Exclude(x => x.CreatedBy, x => x.UpdatedBy))
                .Fields<Quote>(f => f.Exclude(x => x.CreatedBy, x => x.UpdatedBy, x => x.SubmittedBy, x => x.DecidedBy));
        });
        return model;
    }
}
