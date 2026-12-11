package com.foundgine.temporal.worker;

import java.util.concurrent.TimeUnit;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.Worker;
import io.temporal.worker.WorkerFactory;
import java.util.List;

/** Minimal production host for application-provided Temporal workflow/activity modules. */
public final class FoundgineTemporalWorkerMain {
    private FoundgineTemporalWorkerMain() { }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && java.util.Set.of("start", "status", "approve").contains(args[0])) {
            FoundgineTemporalCliMain.main(args);
            return;
        }
        if (args.length > 0 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
            printHelp();
            return;
        }

        var target = env("TEMPORAL_TARGET", "127.0.0.1:7233");
        var namespace = env("TEMPORAL_NAMESPACE", "default");
        var taskQueue = env("FOUNDGINE_TASK_QUEUE", "foundgine-workflows");
        var modules = ServiceLoaderHolder.modules();
        if (modules.isEmpty()) {
            throw new IllegalStateException("No FoundgineTemporalWorkerModule is registered. Add an application module "
                    + "to META-INF/services/com.foundgine.temporal.worker.FoundgineTemporalWorkerModule.");
        }

        var service = WorkflowServiceStubs.newInstance(
                WorkflowServiceStubsOptions.newBuilder().setTarget(target).build());
        var client = WorkflowClient.newInstance(service,
                WorkflowClientOptions.newBuilder().setNamespace(namespace).build());
        var factory = WorkerFactory.newInstance(client);
        Worker worker = factory.newWorker(taskQueue);
        modules.forEach(module -> module.register(worker));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            factory.shutdown();
            service.shutdown();
        }, "foundgine-temporal-shutdown"));
        factory.start();
        System.out.printf("Foundgine Temporal worker started: target=%s namespace=%s taskQueue=%s modules=%d%n",
                target, namespace, taskQueue, modules.size());
        // awaitTermination(long, TimeUnit) returns void in this SDK, so loop on isTerminated() until the shutdown hook runs.
        while (!factory.isTerminated()) {
            factory.awaitTermination(1, TimeUnit.MINUTES);
        }
    }

    private static String env(String name, String fallback) {
        var value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static void printHelp() {
        System.out.println("Foundgine Temporal Worker\n"
                + "Environment:\n"
                + "  TEMPORAL_TARGET       Temporal address (default 127.0.0.1:7233)\n"
                + "  TEMPORAL_NAMESPACE    Temporal namespace (default default)\n"
                + "  FOUNDGINE_TASK_QUEUE   Task queue (default foundgine-workflows)\n"
                + "Application modules are discovered through Java ServiceLoader using "
                + "FoundgineTemporalWorkerModule.");
    }

    private static final class ServiceLoaderHolder {
        private static List<FoundgineTemporalWorkerModule> modules() {
            return java.util.ServiceLoader.load(FoundgineTemporalWorkerModule.class).stream()
                    .map(java.util.ServiceLoader.Provider::get).toList();
        }
    }
}
