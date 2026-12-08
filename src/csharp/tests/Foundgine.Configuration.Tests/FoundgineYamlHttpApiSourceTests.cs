using System;
using System.Collections.Generic;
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

/// <summary>Loopback-server tests of the read-only HTTP source.</summary>
public sealed class FoundgineYamlHttpApiSourceTests : IDisposable
{
    private readonly List<string?> _seenAuth = new();
    private readonly List<string> _seenUri = new();
    private readonly HttpListener _listener = new();
    private readonly string _base;
    private readonly ApiDomainMetadata _domain;
    private readonly IntegrationAuthenticationMetadata _auth = new("crm-oauth", "oauth2", "secrets/crm-oauth");
    private readonly FoundgineYamlHttpApiSource _source;

    private sealed class Credentials(string? secret) : IFoundgineYamlCredentialProvider
    {
        public FoundgineYamlResolvedCredential? Resolve(IntegrationAuthenticationMetadata authentication) =>
            secret is null ? null : new FoundgineYamlResolvedCredential("oauth2", secret);
    }

    public FoundgineYamlHttpApiSourceTests()
    {
        var probe = new TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        var port = ((IPEndPoint)probe.LocalEndpoint).Port;
        probe.Stop();
        _base = $"http://127.0.0.1:{port}";
        _listener.Prefixes.Add(_base + "/");
        _listener.Start();
        _ = Task.Run(Serve);

        var none = new Dictionary<string, string>();
        _domain = new ApiDomainMetadata("crm", "config:crm.base-url", "crm-oauth", new[]
        {
            new ApiEndpointMetadata("get-customer", "GET", "/customers/{id}", none, none, null, null, "5s", null, null),
            new ApiEndpointMetadata("list", "GET", "/customers", new Dictionary<string, string> { ["name"] = "{n}" }, none, null, null, null, null, null),
            new ApiEndpointMetadata("create", "POST", "/customers", none, none, null, null, null, null, null),
        });
        _source = new FoundgineYamlHttpApiSource(_domain, _ => _base, _auth, new Credentials("s3cret"), DecodeJson);
    }

    private async Task Serve()
    {
        while (_listener.IsListening)
        {
            HttpListenerContext ctx;
            try { ctx = await _listener.GetContextAsync().ConfigureAwait(false); }
            catch { return; }
            _seenAuth.Add(ctx.Request.Headers["Authorization"]);
            _seenUri.Add(ctx.Request.RawUrl ?? "");
            var path = ctx.Request.Url!.AbsolutePath;
            var body = Array.Empty<byte>();
            if (path == "/customers/redir")
            {
                ctx.Response.StatusCode = 302;
                ctx.Response.Headers["Location"] = "http://evil.example/x";
            }
            else if (path == "/customers/missing") { ctx.Response.StatusCode = 404; body = "{}"u8.ToArray(); }
            else if (path == "/customers") body = Encoding.UTF8.GetBytes("[{\"Id\":\"1\"},{\"Id\":\"2\"}]");
            else body = Encoding.UTF8.GetBytes("{\"Id\":\"" + path["/customers/".Length..] + "\"}");
            ctx.Response.ContentLength64 = body.Length;
            await ctx.Response.OutputStream.WriteAsync(body).ConfigureAwait(false);
            ctx.Response.Close();
        }
    }

    public void Dispose()
    {
        _source.Dispose();
        _listener.Close();
    }

    [Fact]
    public async Task ReadsRowsWithTemplatesEncodingAndBearerCredential()
    {
        var one = await _source.ReadAsync("get-customer", new Dictionary<string, object?> { ["id"] = "abc" });
        Assert.Equal("abc", one[0]["Id"]);
        Assert.Equal("Bearer s3cret", _seenAuth[0]);

        var many = await _source.ReadAsync("list", new Dictionary<string, object?> { ["n"] = "a b&c" });
        Assert.Equal(2, many.Count);
        Assert.EndsWith("?name=a%20b%26c", _seenUri[1]);

        await _source.ReadAsync("get-customer", new Dictionary<string, object?> { ["id"] = "a/../b" });
        Assert.Contains("a%2F..%2Fb", _seenUri[2]);

        // Cross-language parity: booleans render lower-case, exactly like Java's toString().
        var flag = await _source.ReadAsync("get-customer", new Dictionary<string, object?> { ["id"] = true });
        Assert.Equal("true", flag[0]["Id"]);
    }

    [Fact]
    public async Task FailsClosedOnBadInputsStatusesAndRedirects()
    {
        var empty = new Dictionary<string, object?>();
        await Assert.ThrowsAsync<InvalidOperationException>(() => _source.ReadAsync("get-customer", empty));
        await Assert.ThrowsAsync<InvalidOperationException>(() => _source.ReadAsync("create", empty));
        var missing = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            _source.ReadAsync("get-customer", new Dictionary<string, object?> { ["id"] = "missing" }));
        Assert.Contains("404", missing.Message);
        var redirect = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            _source.ReadAsync("get-customer", new Dictionary<string, object?> { ["id"] = "redir" }));
        Assert.Contains("302", redirect.Message);
        await Assert.ThrowsAsync<ArgumentException>(() => _source.ReadAsync("nope", empty));
    }

    [Fact]
    public async Task RejectsRemotePlainHttpAndUnresolvedCredentials()
    {
        Assert.Throws<InvalidOperationException>(() =>
            new FoundgineYamlHttpApiSource(_domain, _ => "http://example.com", _auth, new Credentials(null), DecodeJson));
        using var noCredential = new FoundgineYamlHttpApiSource(_domain, _ => _base, _auth, new Credentials(null), DecodeJson);
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            noCredential.ReadAsync("get-customer", new Dictionary<string, object?> { ["id"] = "1" }));
    }
}
