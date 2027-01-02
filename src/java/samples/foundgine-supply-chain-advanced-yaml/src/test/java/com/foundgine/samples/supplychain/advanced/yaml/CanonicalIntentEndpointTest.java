package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.data.SupplyChainData;
import com.foundgine.samples.supplychain.advanced.yaml.intent.IntentCaller;
import com.foundgine.samples.supplychain.advanced.yaml.intent.SupplyChainIntentService;
import com.foundgine.samples.supplychain.advanced.yaml.mcp.AdvancedMcpServer;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.AdvancedMcpFacade;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The canonical intent boundary: one provider-neutral intent, run through a real Foundgine engine
 * (resolution, authorization, planning, execution) with the caller supplied by the host. Each test
 * shows one thing the semantic layer does that a hand-written endpoint would have to re-implement.
 */
class CanonicalIntentEndpointTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SupplyChainIntentService SERVICE =
            new SupplyChainIntentService(SupplyChainData.seed());

    private static final String SUPPLIERS_WITH_RISK =
            "{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Name\"},{\"field\":\"RiskScore\"}]}";
    private static final String SUPPLIER_NAMES =
            "{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Name\"}]}";

    private static IntentCaller caller(String tenant, String role) {
        return IntentCaller.resolve(tenant, role, SERVICE.knownTenants());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(IntentCaller caller, String intent) {
        var result = SERVICE.execute(caller, intent).toCompletableFuture().join();
        return (List<Map<String, Object>>) result.get("rows");
    }

    private static SupplyChainIntentService.Failure failureOf(IntentCaller caller, String intent) {
        try {
            SERVICE.execute(caller, intent).toCompletableFuture().join();
        } catch (Throwable t) {
            return SupplyChainIntentService.failure(t);
        }
        return fail("Expected the intent to fail.");
    }

    @Test
    void sameIntentReturnsDifferentFieldsPerRole() {
        var analyst = rows(caller("tenant-a", "analyst"), SUPPLIERS_WITH_RISK);
        var operator = rows(caller("tenant-a", "warehouse_operator"), SUPPLIERS_WITH_RISK);

        assertEquals(2, analyst.size());
        assertTrue(analyst.stream().allMatch(r -> r.containsKey("Supplier.RiskScore")));
        // The operator asked for RiskScore too; the policy removed it instead of failing the intent.
        assertEquals(2, operator.size());
        assertTrue(operator.stream().noneMatch(r -> r.containsKey("Supplier.RiskScore")));
        assertTrue(operator.stream().allMatch(r -> r.containsKey("Supplier.Name")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void explainShowsWhatTheCallersPolicyLeftOfTheIntent() {
        var explained = SERVICE.explain(caller("tenant-a", "warehouse_operator"), SUPPLIERS_WITH_RISK);

        var authorization = (Map<String, Object>) explained.get("authorization");
        assertEquals(List.of("Supplier.RiskScore"), authorization.get("prunedFields"));

        var asAnalyst = SERVICE.explain(caller("tenant-a", "analyst"), SUPPLIERS_WITH_RISK);
        assertEquals(
                List.of(),
                ((Map<String, Object>) asAnalyst.get("authorization")).get("prunedFields"));
        assertNotNull(explained.get("contract"));
    }

    @Test
    void tenantIsolationComesFromThePolicyNotTheIntent() {
        var tenantA = rows(caller("tenant-a", "analyst"), SUPPLIER_NAMES);
        var tenantB = rows(caller("tenant-b", "analyst"), SUPPLIER_NAMES);

        assertEquals(
                Set.of("Kiwi Components", "Pacific Semiconductors"),
                Set.copyOf(tenantA.stream().map(r -> r.get("Supplier.Name")).toList()));
        assertEquals(List.of("Global Metals"), tenantB.stream().map(r -> r.get("Supplier.Name")).toList());
    }

    @Test
    void deniedEntityIsForbiddenAndNamedBySemanticName() {
        var failure = failureOf(caller("tenant-a", "customer"), SUPPLIER_NAMES);

        assertEquals(403, failure.status());
        assertEquals("forbidden", failure.type());
        assertTrue(failure.message().contains("'Supplier'"), failure.message());
        assertFalse(failure.message().contains("EntityId["), failure.message());
    }

    @Test
    void aliasesResolveToTheSemanticEntity() {
        var rows = rows(
                caller("tenant-a", "analyst"),
                "{\"rootEntity\":\"Vendor\",\"selections\":[{\"field\":\"Name\"}]}");

        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> r.containsKey("Supplier.Name")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void relationshipNameExpandsToTheDeclaredPathThroughTheModel() {
        var intent =
                "{\"rootEntity\":\"Product\",\"selections\":[{\"field\":\"Name\"},"
                        + "{\"relationship\":\"shipments\",\"children\":[{\"field\":\"Status\"}]}]}";
        var caller = caller("tenant-a", "analyst");

        var rows = rows(caller, intent);
        assertFalse(rows.isEmpty());
        assertTrue(rows.stream().allMatch(r -> r.containsKey("Product.Name") && r.containsKey("Shipment.Status")));

        // The intent says "shipments"; Foundgine resolved the four-entity path.
        var resolution = (List<Map<String, Object>>) SERVICE.explain(caller, intent).get("resolution");
        assertEquals(
                List.of("Product", "PurchaseOrderLine", "PurchaseOrder", "Shipment"),
                resolution.stream().map(n -> n.get("entity")).toList());
    }

    @Test
    void filterOrderAndLimitAreIntentNotEndpointParameters() {
        var rows = rows(
                caller("tenant-a", "analyst"),
                "{\"rootEntity\":\"Product\",\"selections\":[{\"field\":\"Sku\"},{\"field\":\"UnitPrice\"}],"
                        + "\"filter\":{\"kind\":\"field\",\"field\":\"Category\",\"operator\":\"Eq\",\"value\":\"Electronics\"},"
                        + "\"order\":[{\"field\":\"UnitPrice\",\"direction\":\"Desc\"}],\"limit\":2}");

        assertEquals(2, rows.size());
        assertEquals(List.of("RES-X", "CAP-X"), rows.stream().map(r -> r.get("Product.Sku")).toList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyExecutionCarriesEvidenceAndAReceipt() {
        var result =
                SERVICE.execute(caller("tenant-a", "analyst"), SUPPLIER_NAMES).toCompletableFuture().join();

        var receipt = (Map<String, Object>) result.get("receipt");
        var evidence = (Map<String, Object>) result.get("evidence");
        assertEquals("succeeded", receipt.get("status"));
        assertEquals("in-memory", receipt.get("provider"));
        // The tenant predicate was applied to the root node.
        assertEquals(List.of(0), evidence.get("authorizedNodeIds"));
    }

    @Test
    void identityAndUnknownNamesInTheIntentAreRejected() {
        var analyst = caller("tenant-a", "analyst");

        // Identity-shaped properties are not part of the intent language.
        var smuggled = failureOf(analyst,
                "{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Name\"}],\"tenant\":\"tenant-b\"}");
        assertEquals(400, smuggled.status());
        assertEquals("invalid_intent", smuggled.type());

        var unknownEntity = failureOf(analyst, "{\"rootEntity\":\"Nope\",\"selections\":[{\"field\":\"Name\"}]}");
        assertEquals(400, unknownEntity.status());

        var unknownField = failureOf(analyst, "{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Nmae\"}]}");
        assertEquals(400, unknownField.status());
    }

    @Test
    void unknownTenantOrRoleIsForbiddenAndDefaultsAreLeastPrivileged() {
        assertThrows(SecurityException.class, () -> caller("tenant-z", "analyst"));
        assertThrows(SecurityException.class, () -> caller("tenant-a", "root"));
        assertThrows(SecurityException.class, () -> caller("../x", "analyst"));

        var defaults = caller(null, null);
        assertEquals("tenant-a", defaults.tenantId());
        assertEquals(IntentCaller.DEFAULT_ROLE, defaults.role());
    }

    @Test
    @SuppressWarnings("unchecked")
    void capabilitiesDescribeWhatTheCallerMayRead() {
        var customer = SERVICE.capabilities(caller("tenant-a", "customer"));
        var analyst = SERVICE.capabilities(caller("tenant-a", "analyst"));

        assertNotNull(customer.get("intentShape"));
        assertEquals("DENIED", readAccess(customer, "Supplier"));
        assertEquals("ALLOWED", readAccess(customer, "Product"));
        // Supplier is readable only inside the caller's tenant.
        assertEquals("CONDITIONAL", readAccess(analyst, "Supplier"));
    }

    @SuppressWarnings("unchecked")
    private static String readAccess(Map<String, Object> capabilities, String entity) {
        for (var item : (List<Map<String, Object>>) capabilities.get("entities")) {
            if (entity.equals(item.get("entity"))) {
                return (String) ((Map<String, Object>) item.get("read")).get("access");
            }
        }
        return fail("No capability entry for " + entity);
    }

    @Test
    @SuppressWarnings("unchecked")
    void runtimeIntentHandlerExecutesTheTypedRequestForTheTrustedCaller() {
        var handler = new com.foundgine.samples.supplychain.advanced.yaml.intent.SupplyChainRuntimeIntentHandler(SERVICE);
        var request = com.foundgine.runtime.FoundgineIntentRequest.execute(SERVICE.parseIntent(SUPPLIERS_WITH_RISK));
        var result = handler.handleAsync(request, caller("tenant-a", "analyst"))
                .toCompletableFuture().join();

        assertTrue(result.succeeded());
        var data = (Map<String, Object>) result.data();
        assertEquals(2, data.get("rowCount"));
        assertTrue(((List<Map<String, Object>>) data.get("rows")).getFirst().containsKey("Supplier.RiskScore"));

        var unauthenticated = handler.handleAsync(
                com.foundgine.runtime.FoundgineIntentRequest.capabilities(), null)
                .toCompletableFuture().join();
        assertEquals(com.foundgine.runtime.FoundgineIntentOutcome.UNAUTHENTICATED, unauthenticated.outcome());
    }

    @Test
    void readPathAppliesTheLibraryOpenIntentRules() {
        var endpoint = new com.foundgine.samples.supplychain.advanced.yaml.mcp.AdvancedIntentEndpoint(SERVICE);
        var analyst = caller("tenant-a", "analyst");

        assertTrue(endpoint.invoke(analyst, "EXECUTE", SUPPLIER_NAMES).succeeded());

        var rejected = endpoint.invoke(analyst, "execute", "{");
        assertEquals("invalid_intent", rejected.errorCode());
        assertEquals("The intent is not valid.", rejected.errorMessage());

        var oversized = endpoint.invoke(analyst, "execute", " ".repeat(65_536) + SUPPLIER_NAMES);
        assertEquals("invalid_intent", oversized.errorCode());

        var badId = endpoint.invoke(analyst, "execute", SUPPLIER_NAMES, "not safe");
        assertEquals("invalid_intent", badId.errorCode());
    }

    @Test
    void httpGraphQlAndMcpUseTheSameBoundaryAndCallerComesFromHeadersOnly() throws Exception {
        var auth = new Authorization.Context("tenant-a", Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);
        var facade = new AdvancedMcpFacade(SupplyChainData.seed(), auth);
        var server = new AdvancedMcpServer(facade, "localhost", 0);
        server.start();
        try {
            var base = "http://localhost:" + server.port();
            var client = HttpClient.newHttpClient();

            // HTTP: analyst sees RiskScore, and the response echoes the effective caller.
            var correlatedRequest = HttpRequest.newBuilder(URI.create(base + "/intent"))
                    .header(IntentCaller.ROLE_HEADER, "analyst")
                    .header("X-Correlation-ID", "http-trace-001")
                    .POST(HttpRequest.BodyPublishers.ofString(SUPPLIERS_WITH_RISK)).build();
            var ok = client.send(correlatedRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ok.statusCode());
            var body = JSON.readTree(ok.body());
            assertEquals("ANALYST", body.at("/caller/role").asText());
            assertTrue(body.at("/rows/0").has("Supplier.RiskScore"));
            assertEquals("http-trace-001", body.at("/receipt/correlationId").asText());
            assertFalse(body.at("/receipt/requestId").asText().equals("http-trace-001"));

            // HTTP: no role header means the least privileged role, which may not read suppliers.
            var denied = post(client, base + "/intent", null, SUPPLIER_NAMES);
            assertEquals(403, denied.statusCode());
            assertEquals("forbidden", JSON.readTree(denied.body()).at("/error/type").asText());

            // HTTP: identity in the body is rejected; it never reaches the engine.
            var smuggled = post(client, base + "/intent", "analyst",
                    "{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Name\"}],\"role\":\"analyst\"}");
            assertEquals(400, smuggled.statusCode());

            // HTTP: wrong method and oversized bodies are refused before any parsing.
            var get = client.send(HttpRequest.newBuilder(URI.create(base + "/intent")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(405, get.statusCode());
            var oversized = post(client, base + "/intent", "analyst", "a".repeat(70_000));
            assertEquals(413, oversized.statusCode());

            // HTTP: refusals the router decides still carry the usual error object.
            assertEquals("method_not_allowed", JSON.readTree(get.body()).at("/error/type").asText());
            var unknownRole = post(client, base + "/intent", "nobody", SUPPLIER_NAMES);
            assertEquals(403, unknownRole.statusCode());
            assertTrue(JSON.readTree(unknownRole.body()).at("/error/message").asText().startsWith("Unknown role"));
            var unknownPath = post(client, base + "/intent/nope", "analyst", SUPPLIER_NAMES);
            assertEquals(404, unknownPath.statusCode());
            assertEquals("not_found", JSON.readTree(unknownPath.body()).at("/error/type").asText());

            // MCP: the same service, through the foundgine_intent tool, same header-based caller.
            String mcpReadBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"foundgine_intent\","
                    + "\"arguments\":{\"intent\":{\"rootEntity\":\"Vendor\",\"selections\":[{\"field\":\"Name\"}]}}}}";
            var mcpReadRequest = HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header(IntentCaller.ROLE_HEADER, "analyst")
                    .header("X-Correlation-ID", "mcp-trace-002")
                    .POST(HttpRequest.BodyPublishers.ofString(mcpReadBody)).build();
            var mcp = client.send(mcpReadRequest, HttpResponse.BodyHandlers.ofString());
            var tool = JSON.readTree(mcp.body());
            assertFalse(tool.at("/result/isError").asBoolean());
            JsonNode payload = JSON.readTree(tool.at("/result/content/0/text").asText());
            assertEquals(2, payload.get("rowCount").asInt());
            assertEquals("mcp-trace-002", payload.at("/receipt/correlationId").asText());

            var mcpDenied = post(client, base + "/mcp", null,
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"foundgine_intent\","
                            + "\"arguments\":{\"intent\":{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Name\"}]}}}}");
            var toolDenied = JSON.readTree(mcpDenied.body());
            assertTrue(toolDenied.at("/result/isError").asBoolean());
            assertTrue(toolDenied.at("/result/content/0/text").asText().startsWith("forbidden:"));

            // HTTP mutation: the authenticated caller, not the JSON body, selects tenant/role policy.
            String mutationJson = "{\"tool\":\"place_order\",\"customerId\":1,\"productId\":4,\"quantity\":1,\"idempotencyKey\":\"http-intent-place-1\"}";
            var httpMutation = post(client, base + "/intent/mutation", "supply_chain_manager", mutationJson);
            assertEquals(403, httpMutation.statusCode(), httpMutation.body());

            // The full propose -> dry-run -> approve -> execute-approved lifecycle uses the same handler.
            String approvalMutation = "{\"tool\":\"place_order\",\"mode\":\"dry_run\",\"customerId\":1,\"productId\":4,\"quantity\":1,\"idempotencyKey\":\"http-approval-place-1\"}";
            var dryRun = post(client, base + "/intent/mutation", "supply_chain_manager", approvalMutation);
            assertEquals(200, dryRun.statusCode(), dryRun.body());
            assertTrue(JSON.readTree(dryRun.body()).has("planFingerprint"));
            assertFalse(JSON.readTree(dryRun.body()).has("resultFingerprint"));

            String spoofedMutation = "{\"tool\":\"place_order\",\"mode\":\"approve\",\"customerId\":1,\"productId\":4,\"quantity\":1,\"idempotencyKey\":\"http-approval-place-1\",\"approvedBy\":\"forged-admin\",\"tenantId\":\"tenant-b\",\"role\":\"CUSTOMER\"}";
            var spoofedMutationResponse = post(client, base + "/intent/mutation", "supply_chain_manager", spoofedMutation);
            assertEquals(400, spoofedMutationResponse.statusCode());

            String approveMutation = "{\"tool\":\"place_order\",\"mode\":\"approve\",\"customerId\":1,\"productId\":4,\"quantity\":1,\"idempotencyKey\":\"http-approval-place-1\"}";
            var approved = client.send(HttpRequest.newBuilder(URI.create(base + "/intent/mutation"))
                    .header(IntentCaller.ROLE_HEADER, "supply_chain_manager")
                    .header(IntentCaller.USER_HEADER, "alice")
                    .POST(HttpRequest.BodyPublishers.ofString(approveMutation)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, approved.statusCode(), approved.body());
            String approvalId = JSON.readTree(approved.body()).path("approvalId").asText();
            assertFalse(approvalId.isBlank());
            assertEquals("tenant-a:alice", JSON.readTree(approved.body()).path("approvedBy").asText());

            String executeApproved = "{\"mode\":\"execute_approved\",\"approvalId\":" + JSON.writeValueAsString(approvalId) + "}";
            var wrongTenantApproval = HttpRequest.newBuilder(URI.create(base + "/intent/mutation"))
                    .header(IntentCaller.TENANT_HEADER, "tenant-b")
                    .header(IntentCaller.ROLE_HEADER, "supply_chain_manager")
                    .header(IntentCaller.USER_HEADER, "bob")
                    .header("X-Correlation-ID", "approval-wrong-tenant-010")
                    .POST(HttpRequest.BodyPublishers.ofString(executeApproved)).build();
            var wrongTenantResult = client.send(wrongTenantApproval, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, wrongTenantResult.statusCode());

            var executedApprovalRequest = HttpRequest.newBuilder(URI.create(base + "/intent/mutation"))
                    .header(IntentCaller.ROLE_HEADER, "supply_chain_manager")
                    .header("X-Correlation-ID", "mutation-trace-009")
                    .header(IntentCaller.USER_HEADER, "bob")
                    .POST(HttpRequest.BodyPublishers.ofString(executeApproved)).build();
            var executedApproval = client.send(executedApprovalRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, executedApproval.statusCode(), executedApproval.body());
            var executedJson = JSON.readTree(executedApproval.body());
            assertTrue(executedJson.has("resultFingerprint"));
            assertTrue(executedJson.hasNonNull("receipt"));
            assertEquals(approvalId, executedJson.path("receipt").path("approvalId").asText());
            assertEquals("tenant-a:alice", executedJson.path("receipt").path("approvedBy").asText());
            assertEquals("mutation-trace-009", executedJson.path("receipt").path("correlationId").asText());
            assertFalse(executedJson.path("receipt").path("authorizationFingerprint").asText().isBlank());
            assertFalse(executedJson.path("receipt").path("provider").asText().isBlank());
            var approvalReplayRequest = HttpRequest.newBuilder(URI.create(base + "/intent/mutation"))
                    .header(IntentCaller.ROLE_HEADER, "supply_chain_manager")
                    .header("X-Correlation-ID", "approval-replay-011")
                    .header(IntentCaller.USER_HEADER, "bob")
                    .POST(HttpRequest.BodyPublishers.ofString(executeApproved)).build();
            var approvalReplay = client.send(approvalReplayRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, approvalReplay.statusCode());
            var denialEvents = facade.auditLog().query().stream()
                    .filter(event -> event.category() == com.foundgine.runtime.controlplane.auditlog.AuditEvent.AuditCategory.MUTATION_DENIED)
                    .toList();
            assertTrue(denialEvents.stream().anyMatch(event -> "approval-wrong-tenant-010".equals(event.correlationId())));
            assertTrue(denialEvents.stream().anyMatch(event -> "approval-replay-011".equals(event.correlationId())));
            assertTrue(com.foundgine.runtime.controlplane.auditlog.HashChainedAuditLog.verify(facade.auditLog().query()));

            // MCP mutation delegates through the same runtime mutation handler.
            String mcpMutationBody = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"foundgine_mutation\","
                    + "\"arguments\":{\"mutationJson\":" + JSON.writeValueAsString(mutationJson) + "}}}";
            var mcpMutationRequest = HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header(IntentCaller.ROLE_HEADER, "supply_chain_manager")
                    .header("X-Correlation-ID", "mcp-mutation-trace-003")
                    .POST(HttpRequest.BodyPublishers.ofString(mcpMutationBody)).build();
            var mcpMutation = client.send(mcpMutationRequest, HttpResponse.BodyHandlers.ofString());
            var mcpMutationPayload = JSON.readTree(mcpMutation.body());
            assertTrue(mcpMutationPayload.at("/result/isError").asBoolean(), mcpMutation.body());

            // GraphQL: the library's foundgineIntent and foundgineMutation over the same handler.
            String graphqlBody = JSON.writeValueAsString(Map.of(
                    "query", "query($intent: Any) { foundgineIntent(intent: $intent) }",
                    "variables", Map.of("intent", JSON.readTree(SUPPLIERS_WITH_RISK))));
            var graphqlRequest = HttpRequest.newBuilder(URI.create(base + "/graphql"))
                    .header(IntentCaller.ROLE_HEADER, "analyst")
                    .header("X-Correlation-ID", "graphql-trace-004")
                    .POST(HttpRequest.BodyPublishers.ofString(graphqlBody)).build();
            var graphqlResponse = client.send(graphqlRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, graphqlResponse.statusCode());
            var graphqlData = JSON.readTree(graphqlResponse.body()).at("/data/foundgineIntent");
            assertEquals(2, graphqlData.path("rowCount").asInt(), graphqlResponse.body());
            assertEquals("graphql-trace-004", graphqlData.at("/receipt/correlationId").asText());
            assertTrue(graphqlData.at("/rows/0").has("Supplier.RiskScore"));

            String graphqlMutationBody = JSON.writeValueAsString(Map.of(
                    "query", "mutation($mutation: Any!) { foundgineMutation(mutation: $mutation) }",
                    "variables", Map.of("mutation", JSON.readTree(
                            "{\"tool\":\"place_order\",\"customerId\":1,\"productId\":4,\"quantity\":1,\"idempotencyKey\":\"graphql-intent-place-1\"}"))));
            var graphqlMutation = post(client, base + "/graphql", "supply_chain_manager", graphqlMutationBody);
            var graphqlMutationJson = JSON.readTree(graphqlMutation.body());
            assertTrue(graphqlMutationJson.has("errors"), graphqlMutation.body());

            var graphqlDenied = post(client, base + "/graphql", "customer", graphqlBody);
            assertEquals("forbidden", JSON.readTree(graphqlDenied.body()).at("/errors/0/extensions/code").asText());

            assertEquals(403, post(client, base + "/graphql", "root", graphqlBody).statusCode());
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String role, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (role != null) request.header(IntentCaller.ROLE_HEADER, role);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
