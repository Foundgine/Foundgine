using System.Text.Json;
using Foundgine.Providers.Kafka;
using Xunit;

namespace Foundgine.Kafka.Tests;

public sealed class CdcConnectorTests
{
    private static FoundgineCdcEntityMapping Warehouse() => new(
        "Warehouse", "public", "warehouse", "id", "row_version", ["name", "city"], TenantColumn: "tenant_id");

    private static DebeziumCdcSourceOptions Source()
    {
        var o = new DebeziumCdcSourceOptions
        {
            DatabaseHost = "db", DatabaseName = "supply", DatabaseUser = "cdc", DatabasePassword = "${file:/s:pw}",
            TopicPrefix = "foundgine.supply",
        };
        o.Mappings.Add(Warehouse());
        return o;
    }

    private static DebeziumCdcSinkOptions Sink(FoundgineCdcEntityMapping? mapping = null)
    {
        var o = new DebeziumCdcSinkOptions
        {
            ConnectUrl = "http://connect:8083", SourceTopicPrefix = "foundgine.supply",
            JdbcUrl = "jdbc:postgresql://db/wh", JdbcPassword = "${file:/s:pw}",
        };
        o.Mappings.Add(mapping ?? Warehouse() with { TargetTable = "warehouse_profile" });
        return o;
    }

    [Fact]
    public void Source_captures_only_mapped_columns_of_mapped_tables()
    {
        var c = DebeziumCdcSourceConnector.BuildConfig(Source());
        Assert.Equal("public.warehouse", c["table.include.list"]);
        Assert.Equal(
            "public.warehouse.id,public.warehouse.tenant_id,public.warehouse.row_version,public.warehouse.name,public.warehouse.city",
            c["column.include.list"]);
        Assert.Equal("pgoutput", c["plugin.name"]);
        Assert.Equal("true", c["value.converter.schemas.enable"]);
        Assert.False(c.ContainsKey("transforms"), "CDC publishes native change events; no outbox router.");
    }

    [Fact]
    public void Source_json_is_valid_and_names_the_connector()
    {
        using var doc = JsonDocument.Parse(DebeziumCdcSourceConnector.BuildConnectorJson(Source()));
        Assert.Equal("foundgine-cdc-source", doc.RootElement.GetProperty("name").GetString());
        Assert.Equal("io.debezium.connector.postgresql.PostgresConnector",
            doc.RootElement.GetProperty("config").GetProperty("connector.class").GetString());
    }

    [Fact]
    public void Sink_upserts_and_deletes_into_the_target_table_as_the_guard_role()
    {
        var o = Sink();
        var c = DebeziumCdcSinkConnector.BuildConfig(o, o.Mappings[0]);
        Assert.Equal("foundgine.supply.public.warehouse", c["topics"]);
        Assert.Equal("public.warehouse_profile", c["collection.name.format"]);
        Assert.Equal("upsert", c["insert.mode"]);
        Assert.Equal("true", c["delete.enabled"]);
        Assert.Equal("record_key", c["primary.key.mode"]);
        Assert.Equal("foundgine_sync", c["connection.username"]);
        Assert.Equal("none", c["errors.tolerance"]);
        Assert.Equal("foundgine-cdc-sink-warehouse_profile", DebeziumCdcSinkConnector.ConnectorName(o, o.Mappings[0]));
    }

    [Fact]
    public void Sink_dead_letter_topic_is_per_target_table()
    {
        var o = Sink();
        o.DeadLetterTopicPrefix = "foundgine.dlq";
        var c = DebeziumCdcSinkConnector.BuildConfig(o, o.Mappings[0]);
        Assert.Equal("all", c["errors.tolerance"]);
        Assert.Equal("foundgine.dlq.warehouse_profile", c["errors.deadletterqueue.topic.name"]);
    }

    [Theory]
    [InlineData("name; DROP TABLE x")]
    [InlineData("na\"me")]
    [InlineData("")]
    [InlineData("1abc")]
    public void Unsafe_identifiers_are_rejected(string column)
    {
        var o = Source();
        o.Mappings[0] = Warehouse() with { Columns = [column] };
        Assert.Throws<ArgumentException>(() => DebeziumCdcSourceConnector.BuildConfig(o));
    }

    [Fact]
    public void A_table_cannot_be_mapped_twice() 
    {
        var o = Source();
        o.Mappings.Add(Warehouse());
        Assert.Throws<ArgumentException>(() => DebeziumCdcSourceConnector.BuildConfig(o));
    }

    [Fact]
    public void Guard_sql_is_scoped_to_the_sink_role_and_compares_versions()
    {
        var sql = FoundgineCdcVersionGuard.BuildSql(Warehouse() with { TargetTable = "warehouse_profile" }, "foundgine_sync");
        Assert.Contains("current_user = 'foundgine_sync'", sql);
        Assert.Contains("NEW.\"row_version\" <= OLD.\"row_version\"", sql);
        Assert.Contains("BEFORE UPDATE ON \"public\".\"warehouse_profile\"", sql);
    }

    [Fact]
    public void Guard_function_name_is_stable_and_within_the_identifier_limit()
    {
        var a = FoundgineCdcVersionGuard.FunctionName(Warehouse());
        Assert.Equal(a, FoundgineCdcVersionGuard.FunctionName(Warehouse()));
        Assert.True(a.Length <= 63);
        Assert.NotEqual(a, FoundgineCdcVersionGuard.FunctionName(Warehouse() with { TargetTable = "other" }));
    }

    [Fact]
    public void Guard_rejects_an_unsafe_role()
    {
        Assert.Throws<ArgumentException>(() => FoundgineCdcVersionGuard.BuildSql(Warehouse(), "x'; DROP ROLE y; --"));
    }
}
