using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading.Tasks;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Xunit;
using static Foundgine.Configuration.Tests.StitchingTestSupport;

namespace Foundgine.Configuration.Tests;

/// <summary>
/// Multi-source proof at the configuration level: stitching/customer-orders.yaml is compiled, a Customer comes from a
/// loopback HTTP API source, its Orders come from a DB-style segment, and the two are stitched under separate
/// warrants. Fake per-segment executors stand in for the engine; the real-engine proof is still outstanding.
/// </summary>
public sealed class FoundgineYamlStitchingE2ETests
{
    private static readonly Guid Ada = Guid.Parse("11111111-1111-1111-1111-111111111111");
    private static readonly Guid Order1 = Guid.Parse("aaaaaaaa-0000-0000-0000-000000000001");
    private static readonly Guid Order2 = Guid.Parse("aaaaaaaa-0000-0000-0000-000000000002");

    private sealed class Credentials : IFoundgineYamlCredentialProvider
    {
        public FoundgineYamlResolvedCredential? Resolve(IntegrationAuthenticationMetadata authentication) =>
            new("oauth2", "s3cret");
    }

    [Fact]
    public async Task ApiCustomerAndDbOrdersStitchUnderSeparateWarrants()
    {
        var yaml = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "configuration", "stitching", "customer-orders.yaml"));
        var metadata = FoundgineYamlIntegrationCompiler.RegisterMetadata(
            FoundgineYamlConfigurationCompiler.Compile(yaml), new MetadataRegistry());
        var projector = new FoundgineYamlMappingProjector(metadata, _ => null);

        var probe = new TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        var port = ((IPEndPoint)probe.LocalEndpoint).Port;
        probe.Stop();
        var baseUrl = $"http://127.0.0.1:{port}";
        using var listener = new HttpListener();
        listener.Prefixes.Add(baseUrl + "/");
        listener.Start();
        var server = Task.Run(async () =>
        {
            while (listener.IsListening)
            {
                HttpListenerContext ctx;
                try { ctx = await listener.GetContextAsync(); } catch { return; }
                var body = Encoding.UTF8.GetBytes($"{{\"Id\":\"{Ada}\",\"fullName\":\"Ada Lovelace\"}}");
                ctx.Response.ContentLength64 = body.Length;
                await ctx.Response.OutputStream.WriteAsync(body);
                ctx.Response.Close();
            }
        });

        try
        {
            var domain = metadata.ApiDomains.Single(x => x.Id == "crm");
            var auth = metadata.Authentication.Single(x => x.Id == "crm-oauth");
            using var api = new FoundgineYamlHttpApiSource(domain, _ => baseUrl, auth, new Credentials(), DecodeJson);

            var orders = new[]
            {
                Row(("Id", Order1.ToString()), ("CustomerId", Ada.ToString()), ("Total", "10.50")),
                Row(("Id", Order2.ToString()), ("CustomerId", Ada.ToString()), ("Total", "4")),
            };
            var parentEngine = new FakeSegmentExecutor(async () => (IEnumerable<IReadOnlyDictionary<string, object?>>)
                await api.ReadAsync("get-customer", projector.BuildRequest(new Dictionary<string, object?> { ["Id"] = Ada.ToString() })));
            var childEngine = new FakeSegmentExecutor(orders);
            var stitched = new FoundgineYamlStitchedExecutor(metadata, projector, parentEngine, childEngine);

            var result = await stitched.ExecuteAsync("Customer", "v1", "Orders",
                Request("Customer", Security("w-customer")), _ => Request("Order", Security("w-order")));

            Assert.Single(result);
            Assert.Equal("Ada Lovelace", result[0]["Name"]);
            Assert.Equal(Ada, result[0]["Id"]);
            var attached = (IReadOnlyList<IReadOnlyDictionary<string, object?>>)result[0]["Orders"]!;
            Assert.Equal(2, attached.Count);
            Assert.Equal(10.50m, attached[0]["Total"]);
            Assert.Equal("w-customer", parentEngine.Seen[0].Security!.Warrant.Id);
            Assert.Equal("w-order", childEngine.Seen[0].Security!.Warrant.Id);
        }
        finally
        {
            listener.Close();
            await server;
        }
    }
}
