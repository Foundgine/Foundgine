package com.foundgine.providers.tools.intent;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.providers.tools.mcp.FoundgineIntentMcpTools;
import com.foundgine.providers.tools.mcp.FoundgineMcpServer;
import com.foundgine.runtime.FoundgineIntentOutcome;
import com.foundgine.runtime.FoundgineIntentResult;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class FoundgineOpenIntentTest {
    @Test
    void theCallerComesFromTheHostAndRefusalsKeepTheirCode() throws Exception {
        var intents = new FoundgineOpenIntent<String>(
                (request, caller, cancellation) -> CompletableFuture.completedFuture(
                        FoundgineIntentResult.success(Map.of("caller", caller))),
                json -> { throw new IllegalArgumentException("bad"); });

        assertEquals(FoundgineIntentOutcome.UNAUTHENTICATED, intents.invoke(null, "capabilities", null, null).outcome());
        assertTrue(intents.invoke("alice", "capabilities", null, null).succeeded());
        assertEquals("invalid_intent", intents.invoke("alice", "drop", null, null).errorCode());
        assertEquals("invalid_intent", intents.invoke("alice", "execute", "{}", null).errorCode());

        var server = FoundgineIntentMcpTools.addTo(FoundgineMcpServer.builder(), intents, () -> (String) null).build();
        var reply = server.handleAsync("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"foundgine_intent\",\"arguments\":{\"mode\":\"capabilities\"}}}")
                .toCompletableFuture().get().orElseThrow();
        assertTrue(reply.contains("unauthenticated"));
    }

    @Test
    void mcpPassesTheHostsCorrelationIdToTheHandler() throws Exception {
        var intents = new FoundgineOpenIntent<String>(
                (request, caller, cancellation) -> CompletableFuture.completedFuture(
                        FoundgineIntentResult.success(Map.of("id", request.correlationId()))),
                new com.foundgine.core.serialization.JsonReadIntentAdapter()::parse);
        var call = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"foundgine_intent\","
                + "\"arguments\":{\"intent\":{\"rootEntity\":\"Supplier\",\"selections\":[{\"field\":\"Name\"}]}}}}";

        var server = FoundgineIntentMcpTools
                .addTo(FoundgineMcpServer.builder(), intents, () -> "alice", () -> "trace-7").build();
        var reply = server.handleAsync(call).toCompletableFuture().get().orElseThrow();
        assertTrue(reply.contains("trace-7"), reply);

        var unsafe = FoundgineIntentMcpTools
                .addTo(FoundgineMcpServer.builder(), intents, () -> "alice", () -> "not safe").build();
        var refused = unsafe.handleAsync(call).toCompletableFuture().get().orElseThrow();
        assertTrue(refused.contains("invalid_intent"), refused);
    }

    @Test
    void datesAreIsoStringsAsInCSharp() throws Exception {
        var intents = new FoundgineOpenIntent<String>(
                (request, caller, cancellation) -> CompletableFuture.completedFuture(
                        FoundgineIntentResult.success(Map.of("at", java.time.Instant.parse("2026-01-02T03:04:05Z")))),
                json -> { throw new IllegalArgumentException("bad"); });

        var server = FoundgineIntentMcpTools.addTo(FoundgineMcpServer.builder(), intents, () -> "alice").build();
        var reply = server.handleAsync("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"foundgine_intent\",\"arguments\":{\"mode\":\"capabilities\"}}}")
                .toCompletableFuture().get().orElseThrow();
        assertTrue(reply.contains("2026-01-02T03:04:05Z"), reply);
    }
}
