using System.Security.Claims;
using System.Text.Json;
using Foundgine.Runtime;
using Foundgine.SupplyChain.Advanced.Yaml.Authorization;
using Foundgine.SupplyChain.Advanced.Yaml.Intent;
using Foundgine.SupplyChain.Advanced.Yaml.Mutation;
using Microsoft.AspNetCore.Http;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

/// <summary>
/// Direct execution and self-approval are refused over GraphQL and MCP; two people can write.
/// The sample has no HTTP mutation route. HTTP supplies the demo identity tested here.
/// </summary>
public sealed class ApprovalGateTests
{
    private const string Order =
        "\"tool\":\"place_order\",\"customerId\":1,\"lines\":[{\"productId\":4,\"quantity\":1}],\"idempotencyKey\":\"gate-1\"";

    private sealed class PrincipalProvider(ClaimsPrincipal principal) : IFoundgineIntentPrincipalProvider
    {
        public ClaimsPrincipal? GetCurrentPrincipal() => principal;
    }

    private static ClaimsPrincipal Caller(string subject) => new(new ClaimsIdentity([
        new Claim("sub", subject), new Claim(IntentCaller.TenantClaim, "tenant-a"),
        new Claim(ClaimTypes.Role, nameof(SupplyChainRole.Customer))
    ], "gate-test"));

    private static string Request(string mode) => $$"""{"mode":"{{mode}}",{{Order}}}""";

    private static string ExecuteApproved(string handle) =>
        $$"""{"mode":"execute_approved","approvalId":"{{handle}}"}""";

    private static async Task<string> Approve(SupplyChainMutationDispatcher dispatcher, string subject)
    {
        var approved = await dispatcher.DispatchJsonAsync(Request("approve"), Caller(subject), "gate-approve");
        Assert.Equal("approved", approved.Status);
        return approved.ApprovalHandle!;
    }

    private static async Task<(bool IsError, string Text)> Mcp(
        SupplyChainMutationDispatcher dispatcher, string subject, string json)
    {
        var tools = new FoundgineMutationMcpTools(dispatcher, new PrincipalProvider(Caller(subject)));
        using var payload = JsonDocument.Parse(json);
        var result = await tools.Mutation(payload.RootElement, "gate-mcp");
        var text = ((ModelContextProtocol.Protocol.TextContentBlock)result.Content[0]).Text;
        return (result.IsError == true, text);
    }

    private static async Task<JsonElement> GraphQl(
        SupplyChainMutationDispatcher dispatcher, string subject, string json)
    {
        using var payload = JsonDocument.Parse(json);
        return await new FoundgineMutationGraphQLResolver().FoundgineMutation(
            dispatcher, new PrincipalProvider(Caller(subject)), payload.RootElement, "gate-graphql");
    }

    [Fact]
    public async Task Direct_execution_is_refused_with_or_without_an_explicit_mode()
    {
        var dispatcher = new SupplyChainMutationDispatcher();
        foreach (var json in new[] { Request("execute"), $"{{{Order}}}" })
        {
            var result = await dispatcher.DispatchJsonAsync(json, Caller("alice"), "gate-direct");
            Assert.Equal("denied", result.Status);
            Assert.Contains("requires approval", result.ErrorMessage);
        }

        var mcp = await Mcp(dispatcher, "alice", Request("execute"));
        Assert.True(mcp.IsError);
        Assert.Contains("requires approval", mcp.Text);
        var graphql = await Assert.ThrowsAsync<HotChocolate.GraphQLException>(
            () => GraphQl(dispatcher, "alice", Request("execute")));
        Assert.Contains("requires approval", graphql.Errors[0].Message);
        Assert.DoesNotContain(dispatcher.Audit, x => x.Event == "mutation.executed");
    }

    [Fact]
    public async Task The_approver_cannot_execute_and_the_attempt_uses_up_the_approval()
    {
        var dispatcher = new SupplyChainMutationDispatcher();
        var handle = await Approve(dispatcher, "alice");

        var self = await dispatcher.DispatchJsonAsync(ExecuteApproved(handle), Caller("ALICE"), "gate-self");
        Assert.Equal("self_approval", self.ErrorCode);
        var second = await dispatcher.DispatchJsonAsync(ExecuteApproved(handle), Caller("bob"), "gate-after");
        Assert.Equal("rejected", second.Status);

        var mcp = await Mcp(dispatcher, "alice", ExecuteApproved(await Approve(dispatcher, "alice")));
        Assert.True(mcp.IsError);
        Assert.StartsWith("self_approval", mcp.Text);
        var own = await Approve(dispatcher, "alice");
        var graphql = await Assert.ThrowsAsync<HotChocolate.GraphQLException>(
            () => GraphQl(dispatcher, "alice", ExecuteApproved(own)));
        Assert.Equal("self_approval", graphql.Errors[0].Code);
        Assert.DoesNotContain(dispatcher.Audit, x => x.Event == "mutation.executed");
    }

    [Fact]
    public async Task A_second_person_executes_over_mcp_and_graphql()
    {
        var dispatcher = new SupplyChainMutationDispatcher();

        var mcp = await Mcp(dispatcher, "bob", ExecuteApproved(await Approve(dispatcher, "alice")));
        Assert.False(mcp.IsError);
        Assert.Contains("\"approvedBy\":\"alice\"", mcp.Text);

        var graphql = await GraphQl(dispatcher, "bob", ExecuteApproved(await Approve(dispatcher, "alice")));
        Assert.Equal("executed", graphql.GetProperty("status").GetString());
        Assert.Equal("alice", graphql.GetProperty("receipt").GetProperty("approvedBy").GetString());
    }

    [Fact]
    public async Task The_engine_itself_refuses_direct_and_self_approved_execution()
    {
        var store = new SupplyChainMutationStore();
        var gate = new SupplyChainMutationGate(new PlaceOrderService(store), new CancelOrderService(store));
        const string command = """{"customerId":1,"lines":[{"productId":4,"quantity":1}],"idempotencyKey":"engine-1"}""";

        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => gate.ExecuteDirectAsync(
            gate.Request("place_order", command, "alice", "bob", "tenant-a"), default));

        // No handle store in the way: these two calls rest on the engine's own self-approval check.
        var own = gate.Approve(gate.Request("place_order", command, "alice", "alice", "tenant-a"), "alice");
        await Assert.ThrowsAsync<UnauthorizedAccessException>(
            () => gate.ExecuteApprovedAsync(own, "engine-self", default));

        var approval = gate.Approve(gate.Request("place_order", command, "alice", "alice", "tenant-a"), "alice");
        var asBob = approval with { Request = gate.Request("place_order", command, "alice", "bob", "tenant-a") };
        var receipt = await gate.ExecuteApprovedAsync(asBob, "engine-second", default);
        Assert.False(receipt.Replay);
    }

    [Theory]
    [InlineData("Alice", "alice")]
    [InlineData("two words", null)]
    [InlineData(null, null)]
    public async Task The_demo_user_header_names_the_subject(string? header, string? expected)
    {
        var context = new DefaultHttpContext();
        if (header is not null) context.Request.Headers[IntentCaller.UserHeader] = header;
        await new SupplyChainIntentDemoIdentityMiddleware(_ => Task.CompletedTask).InvokeAsync(context);
        Assert.Equal(expected, context.User.FindFirst("sub")?.Value);
    }
}
