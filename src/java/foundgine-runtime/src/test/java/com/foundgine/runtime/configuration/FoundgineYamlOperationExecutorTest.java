package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FoundgineYamlOperationExecutorTest {
    private static MetadataRegistry registry() {
        var registry = new MetadataRegistry();
        var operation = new IntegrationMetadata.IntegrationOperationMetadata(
                "Customer", "v1", "GetCustomer", "read", "get-customer", List.of(),
                null, null, List.of("customers.read"), null, null, null);
        registry.register(new IntegrationMetadata("CustomerManagement", "v1", "fingerprint",
                List.of(), List.of(), List.of(), List.of(operation)));
        return registry;
    }

    @Test
    void authorizesBeforeInvokingTheHostHandler() {
        AtomicInteger calls = new AtomicInteger();
        var executor = new FoundgineYamlOperationExecutor(registry(), (operation, caller) ->
                CompletableFuture.completedFuture(true), Map.of("GetCustomer", () -> (request, integration, operation) -> {
                    calls.incrementAndGet();
                    return CompletableFuture.completedFuture(new ExecutionResult(List.of()));
                }));
        var result = executor.execute(new FoundgineYamlOperationRequest(
                "CustomerManagement", "v1", "Customer", "v1", "GetCustomer", Map.of("id", "c-1"), null)).toCompletableFuture().join();
        assertNotNull(result);
        assertEquals(1, calls.get());
    }

    @Test
    void deniedOperationNeverInvokesTheHostHandler() {
        AtomicInteger calls = new AtomicInteger();
        var executor = new FoundgineYamlOperationExecutor(registry(), (operation, caller) ->
                CompletableFuture.completedFuture(false), Map.of("GetCustomer", () -> (request, integration, operation) -> {
                    calls.incrementAndGet();
                    return CompletableFuture.completedFuture(new ExecutionResult(List.of()));
                }));
        assertThrows(java.util.concurrent.CompletionException.class, () -> executor.execute(
                new FoundgineYamlOperationRequest("CustomerManagement", "v1", "Customer", "v1", "GetCustomer", null, null))
                .toCompletableFuture().join());
        assertEquals(0, calls.get());
    }
}
