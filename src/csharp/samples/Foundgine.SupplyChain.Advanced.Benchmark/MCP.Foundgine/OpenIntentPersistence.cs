using Foundgine.Providers.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;

namespace Foundgine.SupplyChain.Advanced.OpenIntent;

/// <summary>
/// EF Core wiring for the open-intent sample on the provider's one-line registration. The EF model and the ORM maps
/// derive from the fluent <see cref="OpenIntentModel"/>, which already carries each entity's CLR type.
/// Reflection-based EF model by design: this sample is not Native AOT.
/// </summary>
public static class OpenIntentPersistence
{
    public static IServiceCollection AddOpenIntentPersistence(this IServiceCollection services, NpgsqlDataSource dataSource) =>
        services.AddFoundgineEf(
            OpenIntentSemanticModel.Metadata,
            o => o.UseNpgsql(dataSource),
            options => options.UseEngineProvider());
}
