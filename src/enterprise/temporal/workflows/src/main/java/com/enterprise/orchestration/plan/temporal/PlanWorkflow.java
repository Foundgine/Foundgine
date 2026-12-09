package com.enterprise.orchestration.plan.temporal;

import com.enterprise.orchestration.plan.PlanApplicationFailure;
import com.enterprise.orchestration.plan.PlanFailure;
import com.enterprise.orchestration.plan.PlanInterpreter;
import io.temporal.common.converter.EncodedValues;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.DynamicQueryHandler;
import io.temporal.workflow.DynamicSignalHandler;
import io.temporal.workflow.DynamicWorkflow;
import io.temporal.workflow.Workflow;

/**
 * Hosts native plans on Temporal. One dynamic workflow class serves every plan registered in {@link PlanRegistry}: the workflow
 * type is the plan's name (what starters use), the single argument is the plan input, signals and queries are routed to the
 * interpreter by name. A fresh {@link PlanInterpreter} (and fresh hooks) serves each execution, rebuilt on replay by the same call
 * sequence. A {@code fail} node becomes an {@link ApplicationFailure} of its type; an uncaught activity or child failure keeps its
 * type; a {@code PlanError} (a plan bug) propagates and fails the workflow task rather than the workflow.
 *
 * <p>Register on a worker with {@code worker.registerWorkflowImplementationTypes(PlanWorkflow.class)} after {@link PlanRegistry#install}.
 * Handwritten workflows of the same type must not be registered on the same task queue.
 */
public final class PlanWorkflow implements DynamicWorkflow {
    @Override
    public Object execute(EncodedValues args) {
        var type = Workflow.getInfo().getWorkflowType();
        var registry = PlanRegistry.current();
        var plan = registry.plan(type);
        var interpreter = new PlanInterpreter(plan, new TemporalPlanRuntime(), registry.hooks(type));
        Workflow.registerListener((DynamicSignalHandler) (name, encoded) -> interpreter.signal(name, encoded.get(0, Object.class)));
        Workflow.registerListener((DynamicQueryHandler) (name, encoded) -> interpreter.query(name));
        try {
            return interpreter.run(args.get(0, Object.class));
        } catch (PlanApplicationFailure f) {
            throw f.nonRetryable() ? ApplicationFailure.newNonRetryableFailure(f.getMessage(), f.type()) : ApplicationFailure.newFailure(f.getMessage(), f.type());
        } catch (PlanFailure f) {
            throw ApplicationFailure.newNonRetryableFailure(f.reason(), f.type().isEmpty() ? "PlanFailure" : f.type());
        }
    }
}
