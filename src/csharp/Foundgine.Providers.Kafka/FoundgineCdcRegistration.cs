using Foundgine.Providers.Gateway.Providers;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.Extensions.Hosting;
using Npgsql;

namespace Foundgine.Providers.Kafka;

/// <summary>Registers the source connector and, on the subscriber side, installs the version guards before registering the sinks.</summary>
public sealed class FoundgineCdcBootstrapper : IHostedService
{
    private readonly IHttpClientFactory _http;
    private readonly DebeziumCdcSourceOptions? _source;
    private readonly DebeziumCdcSinkOptions? _sink;
    private readonly NpgsqlDataSource? _dataSource;

    public FoundgineCdcBootstrapper(
        IHttpClientFactory http, DebeziumCdcSourceOptions? source = null, DebeziumCdcSinkOptions? sink = null,
        NpgsqlDataSource? dataSource = null)
    {
        _http = http;
        _source = source;
        _sink = sink;
        _dataSource = dataSource;
    }

    public async Task StartAsync(CancellationToken cancellationToken)
    {
        var client = _http.CreateClient(nameof(FoundgineCdcBootstrapper));
        if (_source is not null)
            await DebeziumCdcSourceConnector.EnsureRegisteredAsync(client, _source, cancellationToken).ConfigureAwait(false);
        if (_sink is not null)
        {
            if (_dataSource is null) throw new InvalidOperationException("The sink side needs an NpgsqlDataSource to install the version guards.");
            // Guards first: once the sink runs it must never be able to overwrite newer rows.
            await FoundgineCdcVersionGuard.ApplyAsync(_dataSource, _sink.Mappings, _sink.GuardRole, cancellationToken).ConfigureAwait(false);
            await DebeziumCdcSinkConnector.EnsureRegisteredAsync(client, _sink, cancellationToken).ConfigureAwait(false);
        }
    }

    public Task StopAsync(CancellationToken cancellationToken) => Task.CompletedTask;
}

public static class FoundgineCdcServiceCollectionExtensions
{
    /// <summary>Publishes this service's mapped tables through Debezium. Registers the connector at start-up.</summary>
    public static IServiceCollection AddFoundgineCdcPublisher(this IServiceCollection services, Action<DebeziumCdcSourceOptions> configure)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(configure);
        var options = new DebeziumCdcSourceOptions();
        configure(options);
        _ = DebeziumCdcSourceConnector.BuildConfig(options); // validate eagerly
        services.AddSingleton(options);
        return AddCommon(services);
    }

    /// <summary>Applies another service's changes to this service's tables. The host supplies <see cref="NpgsqlDataSource"/> (a role that may create triggers).</summary>
    public static IServiceCollection AddFoundgineCdcSubscriber(this IServiceCollection services, Action<DebeziumCdcSinkOptions> configure)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(configure);
        var options = new DebeziumCdcSinkOptions();
        configure(options);
        foreach (var m in options.Mappings) _ = DebeziumCdcSinkConnector.BuildConfig(options, m); // validate eagerly
        services.AddSingleton(options);
        return AddCommon(services);
    }

    private static IServiceCollection AddCommon(IServiceCollection services)
    {
        services.AddHttpClient();
        services.TryAddEnumerable(ServiceDescriptor.Singleton<IHostedService, FoundgineCdcBootstrapper>());
        return services.AddFoundgineProvider<FoundgineDebeziumCdcProvider>();
    }
}
