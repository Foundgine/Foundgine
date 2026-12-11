package com.foundgine.temporal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessStatus;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Operator CLI for starting, querying, and approving Foundgine Temporal processes. */
public final class FoundgineTemporalCliMain {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);

    private FoundgineTemporalCliMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || isHelp(args[0])) {
            printHelp();
            return;
        }
        var command = args[0].toLowerCase(java.util.Locale.ROOT);
        var options = parse(args, 1);
        var target = env("TEMPORAL_TARGET", "127.0.0.1:7233");
        var namespace = env("TEMPORAL_NAMESPACE", "default");
        if ("start".equals(command)) {
            start(options);
            return;
        }

        var service = WorkflowServiceStubs.newInstance(
                WorkflowServiceStubsOptions.newBuilder().setTarget(target).build());
        try {
            var client = WorkflowClient.newInstance(service,
                    WorkflowClientOptions.newBuilder().setNamespace(namespace).build());
            switch (command) {
                case "status" -> {
                    requireOnly(options, "workflow-id");
                    status(client, required(options, "workflow-id"));
                }
                case "approve" -> approve(client, options);
                default -> throw new IllegalArgumentException("Unknown command: " + command);
            }
        } finally {
            service.shutdown();
        }
    }

    private static void start(Map<String, String> args) throws Exception {
        requireOnly(args, "process", "business-key", "payload", "correlation-id");
        var process = required(args, "process");
        var businessKey = required(args, "business-key");
        var payloadPath = Path.of(required(args, "payload"));
        var payloadJson = java.nio.file.Files.readString(payloadPath);
        var starters = java.util.ServiceLoader.load(FoundgineTemporalCliProcessStarter.class)
                .stream().map(java.util.ServiceLoader.Provider::get).toList();
        if (starters.size() != 1) {
            throw new IllegalStateException("Expected exactly one application FoundgineTemporalCliProcessStarter "
                    + "provider, found " + starters.size() + ". The provider must resolve trusted identity and "
                    + "load the process definition from the server-side catalog.");
        }
        var workflowId = starters.get(0).start(process, businessKey, payloadJson, args.get("correlation-id"));
        System.out.println(JSON.writeValueAsString(Map.of(
                "workflowId", workflowId, "process", process, "state", "SUBMITTED")));
    }

    private static void status(WorkflowClient client, String workflowId) throws Exception {
        var workflow = client.newWorkflowStub(TemporalFoundgineProcessContract.class, workflowId);
        FoundgineProcessStatus status = workflow.status();
        System.out.println(JSON.writeValueAsString(status));
    }

    private static void approve(WorkflowClient client, Map<String, String> args) throws Exception {
        requireOnly(args, "workflow-id", "step", "approved", "reason", "decided-by");
        var workflowId = required(args, "workflow-id");
        var step = required(args, "step");
        var approvedText = required(args, "approved");
        if (!"true".equalsIgnoreCase(approvedText) && !"false".equalsIgnoreCase(approvedText)) {
            throw new IllegalArgumentException("--approved must be true or false.");
        }
        var decidedBy = args.getOrDefault("decided-by", env("FOUNDGINE_OPERATOR", ""));
        if (blank(decidedBy)) {
            throw new IllegalArgumentException("Supply --decided-by or set FOUNDGINE_OPERATOR.");
        }
        var decision = new FoundgineApprovalDecision(step, Boolean.parseBoolean(approvedText),
                args.get("reason"), decidedBy);
        var workflow = client.newWorkflowStub(TemporalFoundgineProcessContract.class, workflowId);
        workflow.decide(decision);
        System.out.println(JSON.writeValueAsString(Map.of(
                "workflowId", workflowId, "step", step, "signal", "SENT")));
    }

    private static Map<String, String> parse(String[] args, int start) {
        var parsed = new LinkedHashMap<String, String>();
        for (int i = start; i < args.length; i++) {
            var token = args[i];
            if (!token.startsWith("--") || token.length() == 2) {
                throw new IllegalArgumentException("Expected --option, got: " + token);
            }
            var key = token.substring(2);
            if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                throw new IllegalArgumentException("Missing value for --" + key);
            }
            if (parsed.putIfAbsent(key, args[++i]) != null) {
                throw new IllegalArgumentException("Duplicate option: --" + key);
            }
        }
        return parsed;
    }

    private static void requireOnly(Map<String, String> args, String... allowed) {
        var accepted = java.util.Set.of(allowed);
        for (var key : args.keySet()) {
            if (!accepted.contains(key)) throw new IllegalArgumentException("Unknown option: --" + key);
        }
    }

    private static String required(Map<String, String> args, String key) {
        var value = args.get(key);
        if (blank(value)) throw new IllegalArgumentException("Missing required --" + key);
        return value;
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static boolean isHelp(String value) { return "--help".equals(value) || "-h".equals(value); }

    private static String env(String name, String fallback) {
        var value = System.getenv(name);
        return blank(value) ? fallback : value.trim();
    }

    private static void printHelp() {
        System.out.println("""
                Foundgine Temporal CLI

                Commands:
                  start --process <catalog-name> --business-key <key> --payload <payload.json>
                        [--correlation-id <id>]
                  status --workflow-id <id>
                  approve --workflow-id <id> --step <name> --approved <true|false>
                          [--reason <text>] [--decided-by <operator>]

                Environment:
                  TEMPORAL_TARGET        Temporal address (default 127.0.0.1:7233)
                  TEMPORAL_NAMESPACE     Temporal namespace (default default)
                  FOUNDGINE_OPERATOR     Default approval operator identity

                Start is delegated to exactly one application-provided
                FoundgineTemporalCliProcessStarter. That provider must resolve tenant and
                initiator from trusted host identity and load the process definition from the
                server-side catalog. Agent payloads cannot define executable operations.
                """);
    }
}
