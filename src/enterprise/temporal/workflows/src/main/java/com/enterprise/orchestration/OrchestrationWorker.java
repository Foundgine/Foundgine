package com.enterprise.orchestration;

import com.enterprise.orchestration.fulfilment.CustomerFulfilmentWorkflowImpl;
import com.enterprise.orchestration.semantic.ComposedVocabulary;
import com.enterprise.orchestration.plan.temporal.NativePlans;
import com.enterprise.orchestration.plan.temporal.PlanRegistry;
import com.enterprise.orchestration.plan.temporal.PlanWorkflow;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.WorkerFactory;
import java.nio.file.Path;
import java.util.List;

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
        List<Class<?>> handwritten = List.of(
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
        // FOUNDGINE_NATIVE_PLANS=QuoteToOrderWorkflow,... serves those workflow types from their generated plan instead of the
        // handwritten class (off by default). FOUNDGINE_WORKFLOW_IR points at generated/workflow-ir.v1.json.
        var nativeTypes = NativePlans.requested(env("FOUNDGINE_NATIVE_PLANS", ""));
        if (!nativeTypes.isEmpty()) {
            try {
                var registry = PlanRegistry.fromIr(Path.of(env("FOUNDGINE_WORKFLOW_IR", "generated/workflow-ir.v1.json")), NativePlans.hooksFor(nativeTypes));
                PlanRegistry.install(registry);
                handwritten = NativePlans.handwritten(handwritten, nativeTypes, registry, queue);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("Cannot read the workflow IR for FOUNDGINE_NATIVE_PLANS", e);
            }
            worker.registerWorkflowImplementationTypes(PlanWorkflow.class);
        }
        worker.registerWorkflowImplementationTypes(handwritten.toArray(Class<?>[]::new));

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
