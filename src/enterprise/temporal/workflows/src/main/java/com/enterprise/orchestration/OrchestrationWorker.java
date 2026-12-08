package com.enterprise.orchestration;

import com.enterprise.orchestration.fulfilment.CustomerFulfilmentWorkflowImpl;
import com.enterprise.orchestration.semantic.ComposedVocabulary;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.WorkerFactory;

/** Hosts deterministic workflow definitions only; CRM and ERP activities run in their owning services. */
public final class OrchestrationWorker {
    private OrchestrationWorker() {}

    public static void main(String[] args) {
        var address = env("TEMPORAL_ADDRESS", "localhost:7233");
        var namespace = env("TEMPORAL_NAMESPACE", "enterprise");
        var queue = env("TEMPORAL_ORCHESTRATION_TASK_QUEUE", Contracts.ORCHESTRATION_QUEUE);

        var service = WorkflowServiceStubs.newServiceStubs(
                WorkflowServiceStubsOptions.newBuilder().setTarget(address).build());
        var client = WorkflowClient.newInstance(service,
                WorkflowClientOptions.newBuilder().setNamespace(namespace).build());
        var factory = WorkerFactory.newInstance(client);
        var worker = factory.newWorker(queue);
        var vocabulary = ComposedVocabulary.load();
        worker.registerActivitiesImplementations(
                new GroundingActivitiesImpl(vocabulary), new DomainRegistryActivitiesImpl(vocabulary),
                new ComposeActivitiesImpl(vocabulary));
        worker.registerWorkflowImplementationTypes(
                GroundedIntentWorkflowImpl.class,
                CustomerOnboardingWorkflowImpl.class,
                QuoteToOrderWorkflowImpl.class,
                ReturnProcessingWorkflowImpl.class,
                ReturnResolutionWorkflowImpl.class,
                ErpCrmProjectionWorkflowImpl.class,
                OpenIntentStitchWorkflowImpl.class,
                CustomerFulfilmentWorkflowImpl.class,
                ComposedIntentWorkflowImpl.class,
                BotNegotiationWorkflowImpl.class);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            factory.shutdown();
            service.shutdown();
        }, "temporal-orchestration-shutdown"));

        factory.start();
        System.out.printf("Orchestration worker started: address=%s namespace=%s queue=%s%n",
                address, namespace, queue);
    }

    private static String env(String key, String fallback) {
        var value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
