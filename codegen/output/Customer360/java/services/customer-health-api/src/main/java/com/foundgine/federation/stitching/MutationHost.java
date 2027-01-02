package com.foundgine.federation.stitching;

import com.foundgine.federation.Definitions;
import com.foundgine.federation.FederationCli;
import com.foundgine.federation.mutation.HttpStepPort;
import com.foundgine.federation.mutation.MutationApi;
import com.foundgine.federation.mutation.MutationPlan;
import com.foundgine.federation.sync.SyncPlan;
import io.temporal.client.WorkflowClient;
import io.temporal.worker.WorkerFactory;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * The process behind {@code POST /api/mutations}: the endpoint and the worker that runs its workflows. The worker token
 * carries one tenant, so one host writes for one tenant; the owners refuse any other.
 */
final class MutationHost {
    private MutationHost() {}

    static void run(WorkflowClient client, SyncPlan sync, Path definitions, Map<String, URI> owners, String workerToken,
                    int port, String[] args) throws Exception {
        var plan = MutationPlan.load(sync);
        var federation = Definitions.load(definitions);
        var callers = FederationCli.callerResolver(federation, args).admittingOnly(federation::admitsTenant);

        var factory = WorkerFactory.newInstance(client);
        var worker = factory.newWorker(MutationWorkflow.TASK_QUEUE);
        worker.registerWorkflowImplementationTypes(MutationWorkflowImpl.class);
        worker.registerActivitiesImplementations(new MutationActivitiesImpl(new HttpStepPort(owners, workerToken)));
        factory.start();

        var server = MutationApi.start(new InetSocketAddress("127.0.0.1", port), plan, callers, new TemporalMutationRunner(client));
        System.out.println("serving mutations on port " + server.getAddress().getPort());

        var stopping = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(stopping::countDown));
        stopping.await();
        server.stop(5);
        factory.shutdown();
    }
}
