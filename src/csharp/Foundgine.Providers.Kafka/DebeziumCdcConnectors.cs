using System.Globalization;
using System.Text;
using System.Text.Json;
using Foundgine.Providers.Gateway.Providers;

namespace Foundgine.Providers.Kafka;

internal static class KafkaConnectRest
{
    public static string ConnectorJson(string name, IReadOnlyDictionary<string, string> config)
    {
        using var stream = new MemoryStream();
        using (var w = new Utf8JsonWriter(stream, new JsonWriterOptions { Indented = true }))
        {
            w.WriteStartObject();
            w.WriteString("name", name);
            w.WriteStartObject("config");
            foreach (var (k, v) in config) w.WriteString(k, v);
            w.WriteEndObject();
            w.WriteEndObject();
        }
        return Encoding.UTF8.GetString(stream.ToArray());
    }

    private static string ConfigJson(IReadOnlyDictionary<string, string> config)
    {
        using var stream = new MemoryStream();
        using (var w = new Utf8JsonWriter(stream))
        {
            w.WriteStartObject();
            foreach (var (k, v) in config) w.WriteString(k, v);
            w.WriteEndObject();
        }
        return Encoding.UTF8.GetString(stream.ToArray());
    }

    /// <summary>Idempotent create-or-update: <c>PUT /connectors/{name}/config</c>.</summary>
    public static async Task PutAsync(
        HttpClient http, string connectUrl, string name, IReadOnlyDictionary<string, string> config, CancellationToken cancellationToken)
    {
        var uri = new Uri(new Uri(connectUrl.TrimEnd('/') + "/"), $"connectors/{Uri.EscapeDataString(name)}/config");
        using var content = new StringContent(ConfigJson(config), Encoding.UTF8, "application/json");
        using var response = await http.PutAsync(uri, content, cancellationToken).ConfigureAwait(false);
        if (response.IsSuccessStatusCode) return;
        var body = await response.Content.ReadAsStringAsync(cancellationToken).ConfigureAwait(false);
        // Connect's error text; it does not echo the configuration back.
        throw new InvalidOperationException(
            $"Kafka Connect rejected connector '{name}': HTTP {(int)response.StatusCode} {(body.Length <= 500 ? body : body[..500])}");
    }

    public static void Require(string? value, string name)
    {
        if (string.IsNullOrWhiteSpace(value)) throw new ArgumentException($"{name} is required.", name);
    }
}

/// <summary>
/// Debezium PostgreSQL source connector that captures the mapped entity tables directly (no outbox table). Topic per table:
/// <c>{TopicPrefix}.{schema}.{table}</c>, key = the table's primary key, value = the native Debezium change event
/// (<c>before/after/op</c>). Only the mapped columns are captured. Requires <c>wal_level=logical</c> and a role with REPLICATION.
/// </summary>
public sealed class DebeziumCdcSourceOptions
{
    public string ConnectorName { get; set; } = "foundgine-cdc-source";
    public string ConnectUrl { get; set; } = "http://localhost:8083";
    public string DatabaseHost { get; set; } = "";
    public int DatabasePort { get; set; } = 5432;
    public string DatabaseName { get; set; } = "";
    public string DatabaseUser { get; set; } = "";
    /// <summary>Prefer a Connect config-provider reference such as <c>${file:/secrets/db.properties:password}</c> over a literal.</summary>
    public string DatabasePassword { get; set; } = "";
    /// <summary>Topic namespace, typically <c>foundgine.{service}</c>.</summary>
    public string TopicPrefix { get; set; } = "";
    public string SlotName { get; set; } = "foundgine_cdc_slot";
    public string PublicationName { get; set; } = "foundgine_cdc_pub";
    /// <summary><c>initial</c> snapshots existing rows once, then streams; <c>no_data</c> streams from the current WAL position.</summary>
    public string SnapshotMode { get; set; } = "initial";
    public int HeartbeatIntervalMs { get; set; } = 10_000;
    public List<FoundgineCdcEntityMapping> Mappings { get; } = new();

    internal void Validate()
    {
        KafkaConnectRest.Require(ConnectorName, nameof(ConnectorName));
        KafkaConnectRest.Require(ConnectUrl, nameof(ConnectUrl));
        KafkaConnectRest.Require(DatabaseHost, nameof(DatabaseHost));
        KafkaConnectRest.Require(DatabaseName, nameof(DatabaseName));
        KafkaConnectRest.Require(DatabaseUser, nameof(DatabaseUser));
        KafkaConnectRest.Require(DatabasePassword, nameof(DatabasePassword));
        KafkaConnectRest.Require(TopicPrefix, nameof(TopicPrefix));
        if (DatabasePort is < 1 or > 65535) throw new ArgumentOutOfRangeException(nameof(DatabasePort));
        if (HeartbeatIntervalMs < 0) throw new ArgumentOutOfRangeException(nameof(HeartbeatIntervalMs));
        FoundgineSyncSql.RequireIdentifier(SlotName, nameof(SlotName));
        FoundgineSyncSql.RequireIdentifier(PublicationName, nameof(PublicationName));
        if (Mappings.Count == 0) throw new ArgumentException("At least one mapping is required.", nameof(Mappings));
        foreach (var m in Mappings) m.Validate();
        if (Mappings.GroupBy(m => (m.Schema, m.Table)).Any(g => g.Count() > 1))
            throw new ArgumentException("A table can be mapped only once.", nameof(Mappings));
    }
}

public static class DebeziumCdcSourceConnector
{
    public static SortedDictionary<string, string> BuildConfig(DebeziumCdcSourceOptions o)
    {
        ArgumentNullException.ThrowIfNull(o);
        o.Validate();
        return new SortedDictionary<string, string>(StringComparer.Ordinal)
        {
            ["connector.class"] = "io.debezium.connector.postgresql.PostgresConnector",
            ["tasks.max"] = "1",
            ["plugin.name"] = "pgoutput",
            ["database.hostname"] = o.DatabaseHost,
            ["database.port"] = o.DatabasePort.ToString(CultureInfo.InvariantCulture),
            ["database.user"] = o.DatabaseUser,
            ["database.password"] = o.DatabasePassword,
            ["database.dbname"] = o.DatabaseName,
            ["topic.prefix"] = o.TopicPrefix,
            ["schema.include.list"] = string.Join(',', o.Mappings.Select(m => m.Schema).Distinct(StringComparer.Ordinal)),
            ["table.include.list"] = string.Join(',', o.Mappings.Select(m => $"{m.Schema}.{m.Table}")),
            // Data minimisation: only mapped columns leave the service.
            ["column.include.list"] = string.Join(',',
                o.Mappings.SelectMany(m => m.AllColumns.Select(c => $"{m.Schema}.{m.Table}.{c}"))),
            ["slot.name"] = o.SlotName,
            ["publication.name"] = o.PublicationName,
            ["publication.autocreate.mode"] = "filtered",
            ["snapshot.mode"] = o.SnapshotMode,
            ["heartbeat.interval.ms"] = o.HeartbeatIntervalMs.ToString(CultureInfo.InvariantCulture),
            // The Debezium JDBC sink needs schema-carrying records for both key and value.
            ["key.converter"] = "org.apache.kafka.connect.json.JsonConverter",
            ["key.converter.schemas.enable"] = "true",
            ["value.converter"] = "org.apache.kafka.connect.json.JsonConverter",
            ["value.converter.schemas.enable"] = "true",
        };
    }

    public static string BuildConnectorJson(DebeziumCdcSourceOptions o) => KafkaConnectRest.ConnectorJson(o.ConnectorName, BuildConfig(o));

    public static Task EnsureRegisteredAsync(HttpClient http, DebeziumCdcSourceOptions o, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(http);
        return KafkaConnectRest.PutAsync(http, o.ConnectUrl, o.ConnectorName, BuildConfig(o), cancellationToken);
    }
}

/// <summary>
/// Subscriber side: one Debezium JDBC sink connector per mapped table, upserting into the entity table and deleting on
/// delete events. The sink connects as <see cref="GuardRole"/>, and <see cref="FoundgineCdcVersionGuard"/> installs a trigger that
/// makes that role unable to overwrite a row with an older or equal version. Each connector's consumer group is
/// <c>connect-{connector name}</c>.
/// </summary>
public sealed class DebeziumCdcSinkOptions
{
    public string ConnectorNamePrefix { get; set; } = "foundgine-cdc-sink";
    public string ConnectUrl { get; set; } = "http://localhost:8083";
    /// <summary>Source topic prefix, identical to <see cref="DebeziumCdcSourceOptions.TopicPrefix"/> of the publishing service.</summary>
    public string SourceTopicPrefix { get; set; } = "";
    /// <summary>For example <c>jdbc:postgresql://db:5432/warehouse</c>.</summary>
    public string JdbcUrl { get; set; } = "";
    /// <summary>The dedicated database role the sink uses; the version guard keys on it.</summary>
    public string GuardRole { get; set; } = "foundgine_sync";
    /// <summary>Prefer a Connect config-provider reference over a literal.</summary>
    public string JdbcPassword { get; set; } = "";
    /// <summary>When set, connector-level failures go to <c>{topic}.{target table}</c> instead of stopping the task.</summary>
    public string? DeadLetterTopicPrefix { get; set; }
    public List<FoundgineCdcEntityMapping> Mappings { get; } = new();

    internal void Validate()
    {
        KafkaConnectRest.Require(ConnectorNamePrefix, nameof(ConnectorNamePrefix));
        KafkaConnectRest.Require(ConnectUrl, nameof(ConnectUrl));
        KafkaConnectRest.Require(SourceTopicPrefix, nameof(SourceTopicPrefix));
        KafkaConnectRest.Require(JdbcUrl, nameof(JdbcUrl));
        KafkaConnectRest.Require(JdbcPassword, nameof(JdbcPassword));
        FoundgineSyncSql.RequireIdentifier(GuardRole, nameof(GuardRole));
        if (Mappings.Count == 0) throw new ArgumentException("At least one mapping is required.", nameof(Mappings));
        foreach (var m in Mappings) m.Validate();
    }
}

public static class DebeziumCdcSinkConnector
{
    public static string ConnectorName(DebeziumCdcSinkOptions o, FoundgineCdcEntityMapping m) =>
        $"{o.ConnectorNamePrefix}-{m.EffectiveTargetTable}";

    public static SortedDictionary<string, string> BuildConfig(DebeziumCdcSinkOptions o, FoundgineCdcEntityMapping m)
    {
        ArgumentNullException.ThrowIfNull(o);
        ArgumentNullException.ThrowIfNull(m);
        o.Validate();
        m.Validate();
        var config = new SortedDictionary<string, string>(StringComparer.Ordinal)
        {
            ["connector.class"] = "io.debezium.connector.jdbc.JdbcSinkConnector",
            ["tasks.max"] = "1",
            ["topics"] = m.SourceTopic(o.SourceTopicPrefix),
            ["connection.url"] = o.JdbcUrl,
            ["connection.username"] = o.GuardRole,
            ["connection.password"] = o.JdbcPassword,
            ["insert.mode"] = "upsert",
            ["delete.enabled"] = "true",
            ["primary.key.mode"] = "record_key",
            ["schema.evolution"] = "none",
            ["collection.name.format"] = $"{m.EffectiveTargetSchema}.{m.EffectiveTargetTable}",
            ["key.converter"] = "org.apache.kafka.connect.json.JsonConverter",
            ["key.converter.schemas.enable"] = "true",
            ["value.converter"] = "org.apache.kafka.connect.json.JsonConverter",
            ["value.converter.schemas.enable"] = "true",
            ["errors.tolerance"] = "none",
        };
        if (!string.IsNullOrWhiteSpace(o.DeadLetterTopicPrefix))
        {
            config["errors.tolerance"] = "all";
            config["errors.deadletterqueue.topic.name"] = $"{o.DeadLetterTopicPrefix}.{m.EffectiveTargetTable}";
            config["errors.deadletterqueue.topic.replication.factor"] = "1";
            config["errors.deadletterqueue.context.headers.enable"] = "true";
        }
        return config;
    }

    public static string BuildConnectorJson(DebeziumCdcSinkOptions o, FoundgineCdcEntityMapping m) =>
        KafkaConnectRest.ConnectorJson(ConnectorName(o, m), BuildConfig(o, m));

    public static async Task EnsureRegisteredAsync(HttpClient http, DebeziumCdcSinkOptions o, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(http);
        o.Validate();
        foreach (var m in o.Mappings)
            await KafkaConnectRest.PutAsync(http, o.ConnectUrl, ConnectorName(o, m), BuildConfig(o, m), cancellationToken).ConfigureAwait(false);
    }
}

/// <summary>Discovery descriptor for CDC-based sync.</summary>
public sealed class FoundgineDebeziumCdcProvider : IFoundgineProvider
{
    public string Id => "foundgine.debezium.cdc";
    public string Name => "Debezium change data capture sync";
    public string Version => "1.0.0";
    public FoundgineProviderKind Kind => FoundgineProviderKind.Messaging;
    public FoundgineProviderCapability Capabilities =>
        FoundgineProviderCapability.DurableStorage | FoundgineProviderCapability.OrderedEvents |
        FoundgineProviderCapability.EventReplay | FoundgineProviderCapability.Streaming;
}
