package com.foundgine.extensions.temporal;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.SecurityWarrant;
import com.foundgine.core.semantic.security.warrants.SecurityWarrantConstraints;
import com.foundgine.extensions.temporal.activities.FoundgineNonRetryableOperationException;
import com.foundgine.extensions.temporal.activities.FoundgineOperationActivities;
import com.foundgine.extensions.temporal.activities.FoundgineDomainMetadataDiscovery;
import com.foundgine.extensions.temporal.activities.FoundgineOperationContext;
import com.foundgine.extensions.temporal.activities.IFoundgineTemporalOperation;
import com.foundgine.extensions.temporal.configuration.FoundgineTemporalOptions;
import com.foundgine.extensions.temporal.configuration.UnroutedTopicBehavior;
import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessDefinition;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessState;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessStep;
import com.foundgine.extensions.temporal.hosting.FoundgineProcessCatalog;
import com.foundgine.extensions.temporal.hosting.FoundgineDomainMetadataCatalog;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStartRequest;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStarter;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStatus;
import com.foundgine.extensions.temporal.hosting.InProcessFoundgineWorkflowEngine;
import com.foundgine.extensions.temporal.messaging.FoundgineTemporalOutboxPublisher;
import com.foundgine.providers.outbox.FoundgineOutboxMessage;
import java.time.Duration;
import java.time.Instant;
import java.net.URI;
import com.foundgine.workflow.IntentDomainMetadata;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import com.foundgine.extensions.temporal.mcp.FoundgineTemporalMcpTools;
import com.foundgine.providers.tools.mcp.FoundgineMcpServer;
import java.util.concurrent.atomic.AtomicReference;

class FoundgineTemporalMcpToolsTest {
    private static SecurityExecutionContext context(String subject, String tenant) {
        var warrant = SecurityWarrant.ofDefaults(UUID.randomUUID().toString(), "issuer", subject, "foundgine",
                List.of(), SecurityWarrantConstraints.UNRESTRICTED, Instant.now(), Instant.now().plusSeconds(60),
                "nonce", "key", null, new byte[0]);
        return new SecurityExecutionContext(warrant, subject, "foundgine", tenant, tenant);
    }

    private static String call(FoundgineMcpServer server, String tool, String arguments) throws Exception {
        return server.handleAsync("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
                + tool + "\",\"arguments\":" + arguments + "}}").toCompletableFuture().get().orElseThrow();
    }

    @Test
    void workflowToolsUseTheHostIdentityAndGuardDecisions() throws Exception {
        var catalog = new FoundgineProcessCatalog();
        catalog.add(new FoundgineProcessDefinition("order", List.of(new FoundgineProcessStep("create", "create-order"))));
        IFoundgineTemporalOperation create = new IFoundgineTemporalOperation() {
            @Override public String name() { return "create-order"; }
            @Override public FoundgineOperationResult execute(FoundgineOperationContext c, CancellationToken t) {
                return new FoundgineOperationResult("SO-1");
            }
        };
        var activities = new FoundgineOperationActivities(List.of(create), (tenant, initiator, token) -> context(initiator, tenant));
        try (var engine = new InProcessFoundgineWorkflowEngine(activities)) {
            var starter = new FoundgineWorkflowStarter(engine, catalog, new FoundgineTemporalOptions());
            var who = new AtomicReference<>(context("alice", "t1"));
            var server = FoundgineTemporalMcpTools.addTo(FoundgineMcpServer.builder(), starter, engine, who::get, 1024,
                    c -> c.subject().equals("bob")).build();
            var readOnly = FoundgineTemporalMcpTools.addTo(FoundgineMcpServer.builder(), starter, engine, who::get, 1024,
                    null).build();
            var key = "{\"process\":\"order\",\"businessKey\":\"k1\"}";

            assertTrue(call(server, "foundgine_workflow_start", key).contains("\"isError\":false"));
            assertTrue(call(server, "foundgine_workflow_status", key).contains("\"isError\":false"));
            var decide = "{\"process\":\"order\",\"businessKey\":\"k1\",\"step\":\"create\",\"approved\":true}";
            assertTrue(call(server, "foundgine_workflow_decide", decide).contains("not an eligible approver"));
            assertTrue(call(readOnly, "foundgine_workflow_decide", decide).contains("Unknown tool"));
            who.set(context("alice", "t2"));
            assertTrue(call(server, "foundgine_workflow_status", key).contains("Workflow not found"));
        }
    }

    @Test
    void anEligibleApproverOpensTheGateAndCancelStopsAWorkflow() throws Exception {
        var catalog = new FoundgineProcessCatalog();
        catalog.add(new FoundgineProcessDefinition("gated",
                List.of(new FoundgineProcessStep("create", "create-order", null, true, null))));
        IFoundgineTemporalOperation create = new IFoundgineTemporalOperation() {
            @Override public String name() { return "create-order"; }
            @Override public FoundgineOperationResult execute(FoundgineOperationContext c, CancellationToken t) {
                return new FoundgineOperationResult("SO-1");
            }
        };
        var activities = new FoundgineOperationActivities(List.of(create), (tenant, initiator, token) -> context(initiator, tenant));
        try (var engine = new InProcessFoundgineWorkflowEngine(activities)) {
            var starter = new FoundgineWorkflowStarter(engine, catalog, new FoundgineTemporalOptions());
            var who = new AtomicReference<>(context("alice", "t1"));
            var server = FoundgineTemporalMcpTools.addTo(FoundgineMcpServer.builder(), starter, engine, who::get, 1024,
                    c -> c.subject().equals("bob")).build();

            var approve = "{\"process\":\"gated\",\"businessKey\":\"k1\"}";
            call(server, "foundgine_workflow_start", approve);
            var approveId = starter.workflowId("t1", "gated", "k1");
            awaitApproval(engine, approveId);
            who.set(context("bob", "t1"));
            assertTrue(call(server, "foundgine_workflow_decide",
                    "{\"process\":\"gated\",\"businessKey\":\"k1\",\"step\":\"create\",\"approved\":true}")
                    .contains("\"isError\":false"));
            assertEquals(FoundgineWorkflowStatus.COMPLETED, engine.awaitCompletion(approveId, Duration.ofSeconds(10)));

            var cancel = "{\"process\":\"gated\",\"businessKey\":\"k2\"}";
            call(server, "foundgine_workflow_start", cancel);
            var cancelId = starter.workflowId("t1", "gated", "k2");
            awaitApproval(engine, cancelId);
            assertTrue(call(server, "foundgine_workflow_cancel", cancel).contains("\"isError\":false"));
            assertEquals(FoundgineWorkflowStatus.CANCELED, engine.awaitCompletion(cancelId, Duration.ofSeconds(10)));
        }
    }

    private static void awaitApproval(InProcessFoundgineWorkflowEngine engine, String id) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            var d = engine.describe(id);
            if (d != null && d.process() != null && d.process().pendingApprovalStep() != null) return;
            Thread.sleep(10);
        }
        throw new AssertionError("workflow never reached an approval gate");
    }
}
