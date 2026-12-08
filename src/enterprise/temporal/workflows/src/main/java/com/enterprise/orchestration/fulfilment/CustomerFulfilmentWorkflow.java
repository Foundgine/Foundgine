package com.enterprise.orchestration.fulfilment;

import com.foundgine.workflow.StitchSession.StitchedResult;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** Customer, its ERP customer, open orders with shipments and invoices, stitched from CRM and ERP reads. Read-only. */
@WorkflowInterface
public interface CustomerFulfilmentWorkflow {
    record Input(String tenantId, String correlationId, int customerId) {}

    @WorkflowMethod(name = "CustomerFulfilmentWorkflow")
    StitchedResult run(Input input);
}
