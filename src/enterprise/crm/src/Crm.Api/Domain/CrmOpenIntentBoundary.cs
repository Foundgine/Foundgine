using Crm.Api.Application;
using Foundgine.Core.Abstractions;
using Foundgine.Runtime.Authorization;

namespace Crm.Api.Domain;

/// <summary>
/// The entities and fields an open-intent read may touch, derived from the fluent authorization of
/// <see cref="CrmRoles.Orchestrator"/> in <see cref="CrmAuthorizationConfiguration"/>. Nothing is listed here by hand:
/// an entity is readable when the role is granted a read on it, a field when the role's field selection keeps it.
/// </summary>
public static class CrmOpenIntentBoundary
{
    /// <summary>The compiled authorization of the CRM model.</summary>
    public static FoundgineAuthorizationModel Authorization { get; } = new CrmModel().BuildAuthorization();

    /// <summary>Entity name to the semantic field names the orchestrator role may read.</summary>
    public static IReadOnlyDictionary<string, IReadOnlySet<string>> ReadableFields { get; } = Derive();

    private static IReadOnlyDictionary<string, IReadOnlySet<string>> Derive()
    {
        var role = Authorization.DescribeRole(CrmRoles.Orchestrator);
        var readable = new Dictionary<string, IReadOnlySet<string>>(StringComparer.Ordinal);
        foreach (var entity in role.ReadableEntities)
        {
            var meta = CrmSemantics.Metadata.Get(EntityId.Create(entity.Entity));
            readable[entity.Entity] = meta.EffectiveFields
                .Select(f => f.Name)
                .Where(entity.CanReadField)
                .ToHashSet(StringComparer.Ordinal);
        }
        return readable;
    }
}
