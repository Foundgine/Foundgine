using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ComplianceIncident"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class ComplianceIncidentConfiguration
{
    public static FoundgineModelBuilder ConfigureComplianceIncident(this FoundgineModelBuilder model) => model
        .Persistence<ComplianceIncident>(p =>
        {
            p.ToTable("compliance_incidents");
            p.HasIndex(x => x.SupplierId);
        })
        .IdentityMap<ComplianceIncident>();
}
