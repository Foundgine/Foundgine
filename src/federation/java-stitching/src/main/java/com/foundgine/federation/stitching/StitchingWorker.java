package com.foundgine.federation.stitching;

import com.foundgine.federation.sync.Federation;
import com.foundgine.federation.sync.Migrator;
import com.foundgine.federation.sync.SyncPlan;
import io.temporal.api.enums.v1.WorkflowIdConflictPolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.WorkerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * Entry point of a generated stitching service.
 * Usage: worker|reconcile|stop [--plan sync-plan.v1.json] [--temporal host:port] [--debezium]
 *        mutations --port n [--plan file] [--temporal host:port] [--definitions dir] [--jwt-issuer iss --jwt-audience aud --jwks-uri url]
 * Environment: the database JDBC URL named by the sync plan, FOUNDGINE_SECRET_KAFKA_BOOTSTRAP,
 *              FOUNDGINE_OPERATOR_TOKEN (claims of every owner's write role), optional per-owner URL overrides.
 */
public final class StitchingWorker {
    private StitchingWorker() {}

    private static String option(String[] args, String name) {
        var i = Arrays.asList(args).indexOf(name);
        return i >= 0 && i + 1 < args.length ? args[i + 1] : null;
    }

    private static String required(String name) {
        var value = System.getenv(name);
        if (value == null || value.isEmpty()) throw new IllegalStateException("set " + name);
        return value;
    }

    private static URI url(OwnerEndpoint owner) {
        var override = System.getenv(owner.environmentVariable());
        return URI.create(override != null ? override : owner.defaultUrl());
    }

    public static int run(String[] args, String serviceId, List<OwnerEndpoint> owners, String defaultPlan,
                          String defaultDefinitions) throws Exception {
        var command = args.length > 0 ? args[0] : "";
        if (!List.of("worker", "reconcile", "stop", "mutations").contains(command)) {
            System.err.println("usage: worker|reconcile|stop [--plan file] [--temporal host:port] [--debezium] | mutations --port n");
            return 2;
        }
        if (command.equals("mutations") && option(args, "--port") == null) throw new IllegalArgumentException("--port is required");
        var service = WorkflowServiceStubs.newServiceStubs(WorkflowServiceStubsOptions.newBuilder()
                .setTarget(option(args, "--temporal") != null ? option(args, "--temporal") : "localhost:7233").build());
        var client = WorkflowClient.newInstance(service);

        if (command.equals("mutations")) {
            var endpoints = new HashMap<String, URI>();
            for (var o : owners) endpoints.put(o.serviceId(), url(o));
            var definitions = option(args, "--definitions") != null ? option(args, "--definitions") : defaultDefinitions;
            MutationHost.run(client, SyncPlan.load(Path.of(option(args, "--plan") != null ? option(args, "--plan") : defaultPlan)),
                    Path.of(definitions), endpoints, required("FOUNDGINE_OPERATOR_TOKEN"), Integer.parseInt(option(args, "--port")), args);
            return 0;
        }

        if (!command.equals("worker")) {
            var handle = client.newWorkflowStub(StitchingWorkflow.class, StitchingWorkflow.WORKFLOW_ID);
            if (command.equals("reconcile")) handle.reconcile(); else handle.stop();
            return 0;
        }

        var plan = SyncPlan.load(Path.of(option(args, "--plan") != null ? option(args, "--plan") : defaultPlan));
        var database = Federation.connectionString(plan, serviceId);
        var token = required("FOUNDGINE_OPERATOR_TOKEN");
        var targets = owners.stream().map(o -> new StitchingActivitiesImpl.SnapshotTarget(url(o), token)).toList();

        try (var connection = DriverManager.getConnection(database)) {
            Migrator.migrate(connection, plan, serviceId); // idempotent, checksummed, advisory-locked
        }

        try (var transport = new KafkaTransport(required("FOUNDGINE_SECRET_KAFKA_BOOTSTRAP"));
             var activities = new StitchingActivitiesImpl(plan, serviceId, transport, () -> DriverManager.getConnection(database), targets,
                     HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build(), !Arrays.asList(args).contains("--debezium"))) {
            var factory = WorkerFactory.newInstance(client);
            var worker = factory.newWorker(StitchingWorkflow.TASK_QUEUE);
            worker.registerWorkflowImplementationTypes(StitchingWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            factory.start();

            // One instance per deployment: restarting a worker attaches to the running workflow.
            var stub = client.newWorkflowStub(StitchingWorkflow.class, WorkflowOptions.newBuilder()
                    .setWorkflowId(StitchingWorkflow.WORKFLOW_ID)
                    .setTaskQueue(StitchingWorkflow.TASK_QUEUE)
                    .setWorkflowIdConflictPolicy(WorkflowIdConflictPolicy.WORKFLOW_ID_CONFLICT_POLICY_USE_EXISTING)
                    .build());
            WorkflowClient.start(stub::run, new StitchingInput());

            var stopping = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(stopping::countDown));
            stopping.await();
            factory.shutdown();
        }
        return 0;
    }
}
