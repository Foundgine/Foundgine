package com.foundgine.samples.supplychain.advanced.yaml;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.runtime.MutationPlanApproval;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.data.SupplyChainData;
import com.foundgine.samples.supplychain.advanced.yaml.intent.IntentCaller;
import com.foundgine.samples.supplychain.advanced.yaml.mcp.AdvancedMcpServer;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.AdvancedMcpFacade;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.AdvancedMutationPipeline;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.MutationWarrantAuthority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Direct execution and self-approval are refused over HTTP, GraphQL and MCP; two people can write. */
class ApprovalGateTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();
    private SupplyChainData data;
    private AdvancedMcpServer server;

    @BeforeEach
    void start() throws Exception {
        data = SupplyChainData.seed();
        var auth = new Authorization.Context(
                "tenant-a", Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);
        server = new AdvancedMcpServer(new AdvancedMcpFacade(data, auth), "localhost", 0);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void httpRefusesDirectExecutionAndSelfApprovalAndAllowsASecondPerson() throws Exception {
        int before = data.orderItems.size();

        var direct = http("alice", order("execute", "gate-http"));
        assertEquals(403, direct.statusCode(), direct.body());
        assertTrue(direct.body().contains("requires approval"), direct.body());

        var unnamed = http(null, order("approve", "gate-http"));
        assertEquals(403, unnamed.statusCode(), unnamed.body());
        assertTrue(unnamed.body().contains("approval_requires_user"), unnamed.body());

        String own = approve("alice", "gate-http");
        var self = http("ALICE", executeApproved(own));
        assertEquals(403, self.statusCode(), self.body());
        assertTrue(self.body().contains("self_approval"), self.body());
        // The refused attempt used up the handle, even for a second person.
        assertEquals(400, http("bob", executeApproved(own)).statusCode());

        String approval = approve("alice", "gate-http");
        var anonymous = http(null, executeApproved(approval));
        assertEquals(403, anonymous.statusCode(), anonymous.body());
        assertEquals(before, data.orderItems.size(), "nothing may be written by a refused request");

        var second = http("bob", executeApproved(approval));
        assertEquals(200, second.statusCode(), second.body());
        assertEquals("tenant-a:alice", JSON.readTree(second.body()).at("/receipt/approvedBy").asText());
        assertEquals(before + 1, data.orderItems.size());
    }

    @Test
    void mcpRefusesDirectExecutionApprovalAndSelfExecution() throws Exception {
        int before = data.orderItems.size();

        assertRefused(mcp("alice", order("execute", "gate-mcp")), "requires approval");
        assertRefused(mcp("alice", order("approve", "gate-mcp")), "not available over MCP");

        String own = approve("alice", "gate-mcp");
        assertRefused(mcp("alice", executeApproved(own)), "self_approval");
        assertEquals(before, data.orderItems.size());

        String approval = approve("alice", "gate-mcp");
        var second = mcp("agent-7", executeApproved(approval));
        assertTrue(!second.at("/result/isError").asBoolean(), second.toString());
        assertEquals(before + 1, data.orderItems.size());
    }

    @Test
    void graphQlRefusesDirectExecutionAndSelfApproval() throws Exception {
        int before = data.orderItems.size();

        var direct = graphQl("alice", order("execute", "gate-graphql"));
        assertTrue(direct.at("/errors/0/message").asText().contains("requires approval"), direct.toString());

        String own = graphQl("alice", order("approve", "gate-graphql"))
                .at("/data/foundgineMutation/approvalId").asText();
        var self = graphQl("alice", executeApproved(own));
        assertEquals("self_approval", self.at("/errors/0/extensions/code").asText(), self.toString());
        assertEquals(before, data.orderItems.size());

        String approval = approve("alice", "gate-graphql");
        var second = graphQl("bob", executeApproved(approval));
        assertTrue(!second.has("errors"), second.toString());
        assertEquals(before + 1, data.orderItems.size());
    }

    @Test
    void theEngineItselfRefusesDirectAndSelfApprovedExecution() {
        int before = data.orderItems.size();
        var auth = new Authorization.Context(
                "tenant-a", Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);
        var pipeline = new AdvancedMutationPipeline(data, auth, new InMemoryAuditLog(), new MutationWarrantAuthority())
                .requireApproval(true);
        var request = pipeline.createPlaceOrderRequest("tenant-a:alice", 1, 4, 1, "gate-engine");

        assertThrows(Exception.class, () -> pipeline
                .executeAsync(pipeline.asCaller(request, "tenant-a:bob", "tenant-a")).toCompletableFuture().join());

        // No host check or handle store in the way: this rests on the engine's own self-approval check.
        var approval = pipeline.approve(request, "tenant-a:alice");
        var self = assertThrows(Exception.class, () -> pipeline
                .executeApprovedAsync(presentedBy(pipeline, approval, "tenant-a:alice")).toCompletableFuture().join());
        assertTrue(self.toString().contains("subject who approved it"), self.toString());
        assertEquals(before, data.orderItems.size());

        pipeline.executeApprovedAsync(presentedBy(pipeline, approval, "tenant-a:bob")).toCompletableFuture().join();
        assertEquals(before + 1, data.orderItems.size());
    }

    private static MutationPlanApproval presentedBy(
            AdvancedMutationPipeline pipeline, MutationPlanApproval approval, String executor) {
        return new MutationPlanApproval(
                pipeline.asCaller(approval.request(), executor, "tenant-a"), approval.approvalId(),
                approval.planFingerprint(), approval.approvedBy(), approval.approvedAt());
    }

    @Test
    void aCustomerApprovesOnlyTheirOwnOrder() throws Exception {
        int before = data.orderItems.size();

        // Ownership is checked at execution, against the approver: bob's approval of customer 1 cannot write.
        var other = asCustomer("bob", order("approve", "gate-other"));
        assertEquals(200, other.statusCode(), other.body());
        var refused = asCustomer("alice", executeApproved(JSON.readTree(other.body()).path("approvalId").asText()));
        assertEquals(403, refused.statusCode(), refused.body());
        assertEquals(before, data.orderItems.size());

        var own = asCustomer("alice", order("approve", "gate-owner"));
        assertEquals(200, own.statusCode(), own.body());
        var executed = asCustomer("bob", executeApproved(JSON.readTree(own.body()).path("approvalId").asText()));
        assertEquals(200, executed.statusCode(), executed.body());
        assertEquals(before + 1, data.orderItems.size());
    }

    private HttpResponse<String> asCustomer(String user, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/intent/mutation"))
                .header(IntentCaller.ROLE_HEADER, "customer")
                .header(IntentCaller.USER_HEADER, user)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String approve(String user, String key) throws Exception {
        var response = http(user, order("approve", key));
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body()).path("approvalId").asText();
    }

    private static String order(String mode, String key) {
        return "{\"tool\":\"place_order\",\"mode\":\"" + mode
                + "\",\"customerId\":1,\"productId\":4,\"quantity\":1,\"idempotencyKey\":\"" + key + "\"}";
    }

    private static String executeApproved(String approvalId) {
        return "{\"mode\":\"execute_approved\",\"approvalId\":\"" + approvalId + "\"}";
    }

    private static void assertRefused(JsonNode response, String reason) {
        assertTrue(response.at("/result/isError").asBoolean(), response.toString());
        assertTrue(response.at("/result/content/0/text").asText().contains(reason), response.toString());
    }

    private JsonNode mcp(String user, String mutation) throws Exception {
        var body = JSON.writeValueAsString(Map.of(
                "jsonrpc", "2.0", "id", 1, "method", "tools/call",
                "params", Map.of("name", "foundgine_mutation", "arguments", Map.of("mutationJson", mutation))));
        return JSON.readTree(post("/mcp", user, body).body());
    }

    private JsonNode graphQl(String user, String mutation) throws Exception {
        var body = JSON.writeValueAsString(Map.of(
                "query", "mutation($mutation: Any!) { foundgineMutation(mutation: $mutation) }",
                "variables", Map.of("mutation", JSON.readTree(mutation))));
        return JSON.readTree(post("/graphql", user, body).body());
    }

    private HttpResponse<String> http(String user, String body) throws Exception {
        return post("/intent/mutation", user, body);
    }

    private HttpResponse<String> post(String path, String user, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path))
                .header(IntentCaller.ROLE_HEADER, "supply_chain_manager")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (user != null) request.header(IntentCaller.USER_HEADER, user);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
