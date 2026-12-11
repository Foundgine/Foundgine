package com.foundgine.extensions.temporal.hosting;

import com.foundgine.extensions.temporal.configuration.FoundgineTemporalOptions;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessDefinition;
import com.foundgine.extensions.temporal.contracts.FoundgineProcessInput;
import com.foundgine.extensions.temporal.observability.FoundgineTemporalDiagnostics;
import java.util.Objects;
import java.util.regex.Pattern;

public final class FoundgineWorkflowStarter implements IFoundgineWorkflowStarter {
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9._:\\-]{1,128}$");
    private final IFoundgineWorkflowClient client;
    private final FoundgineProcessCatalog catalog;
    private final FoundgineTemporalOptions options;

    public FoundgineWorkflowStarter(IFoundgineWorkflowClient client, FoundgineProcessCatalog catalog,
            FoundgineTemporalOptions options) {
        this.client = Objects.requireNonNull(client, "client");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.options = Objects.requireNonNull(options, "options");
    }
    @Override public String workflowId(String tenantId, String process, String businessKey) {
        check("tenant", tenantId); check("process", process); check("businessKey", businessKey);
        return options.workflowIdPrefix + "/" + tenantId + "/" + process + "/" + businessKey;
    }
    private static void check(String name, String value) {
        if (value == null || !SAFE_SEGMENT.matcher(value).matches())
            throw new IllegalArgumentException("Invalid " + name
                    + ": 1–128 chars of letters, digits, '.', '_', ':' or '-'.");
    }

    @Override public FoundgineWorkflowStartResult start(FoundgineWorkflowStartRequest request) {
        Objects.requireNonNull(request, "request");
        var definition = catalog.tryGet(request.process())
                .orElseThrow(() -> new IllegalArgumentException("Unknown process '" + request.process() + "'."));
        return startDefinition(request.tenantId(), request.initiator(), request.process(), request.businessKey(),
                request.payloadJson(), definition, request.correlationId(), request.sourceMessageId());
    }

    @Override public FoundgineWorkflowStartResult startFederated(FoundgineFederatedWorkflowStartRequest request) {
        Objects.requireNonNull(request, "request");
        var registration = catalog.tryGetFederated(request.process())
                .orElseThrow(() -> new IllegalArgumentException("Unknown federated workflow '" + request.process() + "'."));
        var definition = FoundgineTemporalPlanMapper.map(registration.plan(), registration.workflowName(),
                registration.workflowVersion(), request.groundedPlan(), registration.bindingResolver());
        return startDefinition(request.tenantId(), request.initiator(), request.process(), request.businessKey(),
                request.payloadJson(), definition, request.correlationId(), request.sourceMessageId());
    }

    private FoundgineWorkflowStartResult startDefinition(String tenant, String initiator, String process,
            String businessKey, String payload, FoundgineProcessDefinition definition, String correlationId,
            java.util.UUID sourceMessageId) {
        var id = workflowId(tenant, process, businessKey);
        var input = new FoundgineProcessInput(tenant, initiator, businessKey, payload, definition,
                options.toActivityPolicy(), correlationId, sourceMessageId, options.intentHooks);
        boolean started = client.start(id, input);
        FoundgineTemporalDiagnostics.recordStart(process, started ? "started" : "duplicate");
        return new FoundgineWorkflowStartResult(id, !started);
    }
}
