using Foundgine.Core.Semantic.Configuration;

namespace Foundgine.SupplyChain.Domain;

/// <summary>
/// Maps a semantic model type onto its ERP storage row by convention: every value-typed or string member maps to the
/// member of the same name and type. The mapping lives outside both types, so the application model and the ERP row
/// never reference each other (the layered design this fixture exists to exercise).
/// </summary>
internal sealed class ConventionEntityMap<TModel, TEntity> : FoundgineEntityMap<TModel, TEntity>
{
    public override void Configure(FoundgineEntityMapBuilder<TModel, TEntity> map) => map.Convention();
}
