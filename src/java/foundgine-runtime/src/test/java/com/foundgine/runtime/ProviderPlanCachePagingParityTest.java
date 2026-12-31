package com.foundgine.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.security.IProviderSecurityConformanceEvaluator;
import com.foundgine.core.execution.security.ProviderSecurityConformanceResult;
import com.foundgine.core.semantic.*;
import com.foundgine.runtime.authorization.AllowAllSemanticAuthorizationPolicy;
import com.foundgine.core.semantic.query.SemanticFieldFilter;
import com.foundgine.core.semantic.query.SemanticFilterOperator;
import com.foundgine.core.semantic.query.SemanticQueryOptions;
import com.foundgine.core.semantic.security.SecurityInvariantRegistry;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

/** Mirrors ProviderPlanCachePagingTests.cs: a compiled plan holds its page size and cursor. */
class ProviderPlanCachePagingParityTest {

    private static final EntityId CUSTOMER = EntityId.create("Customer");
    private static final FieldId CUSTOMER_ID = FieldId.create("Customer", "Id");

    @Test
    void theSamePageAgainExecutesFromTheCache() {
        run(10, null, null, 10, null, null, 1);
    }

    @Test
    void anotherPageSizeExecutes() {
        run(10, null, null, 20, null, null, 2);
    }

    @Test
    void anotherOffsetExecutes() {
        run(10, 0, null, 10, 10, null, 2);
    }

    @Test
    void anotherCursorExecutes() {
        run(10, null, "page-1", 10, null, "page-2", 2);
    }

    private static void run(
            Integer limit, Integer offset, String after,
            Integer nextLimit, Integer nextOffset, String nextAfter, int compilations) {
        var compiler = new CountingCompiler();
        var engine =
                new FoundgineEngine(
                        new FoundgineOptions()
                                .model(new SemanticModelBuilder()
                                        .entity(CUSTOMER, "Customer", e -> e.identity(CUSTOMER_ID, "Id"))
                                        .build())
                                .authorizationPolicy(new AllowAllSemanticAuthorizationPolicy()),
                        compiler,
                        new TestExecutionProvider());

        for (var request : List.of(
                page(limit, offset, after),
                page(nextLimit, nextOffset, nextAfter),
                page(limit, offset, after)))
            engine.executeAsync(request, null).toCompletableFuture().join();

        // One compilation per distinct page; the repeated page is served from the cache.
        assertEquals(compilations, compiler.count.get());
    }

    private static SemanticRequest page(Integer limit, Integer offset, String after) {
        return new SemanticRequest(
                CUSTOMER,
                List.of(new SemanticSelection(CUSTOMER_ID, null, List.of())),
                new SemanticQueryOptions(null, List.of(), limit, offset, after),
                null);
    }

    private static final class CountingCompiler
            implements IProviderPlanCompiler,
                    ISecurityInvariantProviderCompiler,
                    IProviderSecurityConformanceEvaluator {
        final AtomicInteger count = new AtomicInteger();

        @Override
        public java.util.Collection<String> preservedSecurityInvariants() {
            return SecurityInvariantRegistry.allInvariants().stream().map(x -> x.id()).toList();
        }

        @Override
        public ProviderSecurityConformanceResult evaluate(ExecutionIR ir, ProviderPlan plan) {
            var required = ir.requiredSecurityInvariants();
            return new ProviderSecurityConformanceResult(
                    plan.provider(), required, required, List.of());
        }

        @Override
        public ProviderPlan compile(ExecutionIR ir) {
            count.incrementAndGet();
            var plan = new TestPlan();
            com.foundgine.core.execution.ExecutionIRBoundary.bindProviderPlan(ir, plan);
            return plan;
        }
    }

    private static final class TestExecutionProvider implements IExecutionProvider {
        @Override
        public CompletionStage<ExecutionResult> executeAsync(
                ProviderPlan plan, ExecutionContext context, CancellationToken cancellationToken) {
            return CompletableFuture.completedFuture(new ExecutionResult(List.of()));
        }
    }

    private static final class TestPlan extends ProviderPlan {
        TestPlan() {
            super("test");
        }
    }
}
