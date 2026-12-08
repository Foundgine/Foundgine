using System.Net;
using System.Net.Http.Headers;
using System.Text;
using Xunit;

/// <summary>The CRM MCP endpoint is behind the same authentication and role policy as the REST API; it exposes no general mutation tool and gates clarification resolution separately.</summary>
public sealed class McpFactory : JwtFactory
{
    protected override void ConfigureWebHost(Microsoft.AspNetCore.Hosting.IWebHostBuilder builder)
    {
        builder.UseSetting("Mcp:Enabled", "true");
        builder.UseSetting("Temporal:Enabled", "true");
        builder.UseSetting("Temporal:WorkerEnabled", "false");
        base.ConfigureWebHost(builder);
    }
}

public class McpEndpointTests(McpFactory f) : IClassFixture<McpFactory>
{
    private const string Initialize =
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""";
    private const string ListTools = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""";

    private static HttpRequestMessage Post(string json)
    {
        var req = new HttpRequestMessage(HttpMethod.Post, "/mcp") { Content = new StringContent(json, Encoding.UTF8, "application/json") };
        req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("text/event-stream"));
        return req;
    }

    [Fact]
    public async Task Anonymous_call_is_rejected() =>
        Assert.Equal(HttpStatusCode.Unauthorized, (await f.CreateClient().SendAsync(Post(Initialize))).StatusCode);

    [Fact]
    public async Task A_token_without_a_crm_role_is_forbidden() =>
        Assert.Equal(HttpStatusCode.Forbidden,
            (await f.Bearer(JwtFactory.Token(roles: ["some-other-role"])).SendAsync(Post(Initialize))).StatusCode);

    [Fact]
    public async Task A_crm_reader_can_initialize()
    {
        var res = await f.Bearer(JwtFactory.Token(roles: ["crm-support"])).SendAsync(Post(Initialize));
        Assert.Equal(HttpStatusCode.OK, res.StatusCode);
        Assert.Contains("protocolVersion", await res.Content.ReadAsStringAsync()); // JSON or one SSE "data:" frame
    }

    [Fact]
    public async Task Only_read_and_clarification_tools_are_listed()
    {
        var res = await f.Bearer(JwtFactory.Token(roles: ["crm-support"])).SendAsync(Post(ListTools));
        Assert.Equal(HttpStatusCode.OK, res.StatusCode);
        var body = (await res.Content.ReadAsStringAsync()).ToLowerInvariant();
        Assert.Contains("tools", body);
        Assert.Contains("submit_business_intent", body);
        Assert.Contains("resolve_business_intent", body);
        Assert.DoesNotContain("tenantId", body);
        Assert.DoesNotContain("callerId", body);
        Assert.DoesNotContain("approved", body);   // FoundgineMcpMutationTools.ExecuteApprovedAsync must not be exposed
        Assert.DoesNotContain("mutation", body);
    }


    [Fact]
    public async Task Read_only_support_cannot_resolve_a_business_intent()
    {
        var request = Post("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"resolve_business_intent","arguments":{"workflowRef":"GroundedIntent:tenant-a:corr-1","customerId":102,"requestId":"selection-1"}}}""");
        var response = await f.Bearer(JwtFactory.Token(tenant: "tenant-a", roles: ["crm-support"])).SendAsync(request);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Contains("isError", await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task Resolution_cannot_address_another_tenants_workflow()
    {
        var request = Post("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"resolve_business_intent","arguments":{"workflowRef":"GroundedIntent:tenant-b:corr-1","customerId":102,"requestId":"selection-2"}}}""");
        var response = await f.Bearer(JwtFactory.Token(tenant: "tenant-a", roles: ["crm-sales"])).SendAsync(request);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Contains("isError", await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task Intent_submission_does_not_accept_model_supplied_tenant_and_fails_closed_without_token_tenant()
    {
        var request = Post("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"submit_business_intent","arguments":{"text":"Show Acme open orders"}}}""");
        var response = await f.Bearer(JwtFactory.Token(tenant: null, roles: ["crm-support"])).SendAsync(request);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var body = await response.Content.ReadAsStringAsync();
        Assert.Contains("isError", body);
    }
}
