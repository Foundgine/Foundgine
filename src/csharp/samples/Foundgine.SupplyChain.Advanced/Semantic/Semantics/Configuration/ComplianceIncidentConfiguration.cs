using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ComplianceIncident"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ComplianceIncidentConfiguration
{
    public static FoundgineModelBuilder ConfigureComplianceIncident(this FoundgineModelBuilder model) => model
        .Semantic<ComplianceIncident>(s => s.IsEvent(x => x.OccurredOn))
        .Persistence<ComplianceIncident>(p =>
        {
            p.ToTable("compliance_incidents");
            p.HasIndex(x => x.SupplierId);
        })
        .Configure<FoundgineIdentityEntityMap<ComplianceIncident>>();
}
