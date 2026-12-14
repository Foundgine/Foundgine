package com.foundgine.workflow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ForkJoinPool;

/** Dependency-free regression checks for the compiler-generated semantic workflow runtime. */
public final class CompiledSemanticWorkflowTest {
    public static void main(String[] args) throws Exception {
        var json = Files.readString(Path.of(args[0]));
        var catalog = CompiledSemanticWorkflow.Catalog.fromJson(json);
        var plan = catalog.get("supplier-risk-review");
        if (!plan.input().equals(new CompiledSemanticWorkflow.EvidenceReference("supplier-risk-review-request", "1.0.0")))
            throw new AssertionError("Workflow input Evidence was not retained.");
        var supplierStep = plan.steps().stream().filter(s -> s.id().equals("supplier")).findFirst().orElseThrow();
        var purchaseOrderStep = plan.steps().stream().filter(s -> s.id().equals("purchase-orders")).findFirst().orElseThrow();
        if (!supplierStep.joinFields().contains("Id") || !purchaseOrderStep.joinFields().containsAll(List.of("Id", "SupplierId")))
            throw new AssertionError("Relationship join fields were not retained in generated workflow IR.");
        var calls = Collections.synchronizedList(new ArrayList<CompiledSemanticWorkflow.OperationCall>());
        var authorized = Collections.synchronizedList(new ArrayList<String>());
        var result = CompiledSemanticWorkflow.execute(catalog, "supplier-risk-review", "host-security-ref",
                plan.input(), Map.of("supplierName", "Northwind Components"),
                (ref, workflow, step) -> {
                    if (!ref.equals("host-security-ref")) throw new AssertionError("Untrusted security context.");
                    authorized.add(step.id());
                }, call -> {
                    calls.add(call);
                    return switch (call.step().id()) {
                        case "supplier" -> List.of(Map.of("Id", 7, "Name", "Northwind Components", "Country", "NZ"));
                        case "purchase-orders" -> List.of(Map.of("Id", 42, "ExpectedArrival", "2026-12-12", "SupplierId", 7));
                        case "certifications", "incidents", "order-lines", "shipments" -> List.of();
                        default -> throw new AssertionError("Unexpected operation " + call.step().id());
                    };
                }, ForkJoinPool.commonPool());
        if (result.steps().size() != 6 || calls.size() != 6 || authorized.size() != 6)
            throw new AssertionError("Expected every generated step to be authorized and executed.");
        var supplier = calls.stream().filter(c -> c.step().id().equals("supplier")).findFirst().orElseThrow();
        if (!"Northwind Components".equals(supplier.filters().get("Name")))
            throw new AssertionError("Input Evidence was not bound to Supplier.Name.");
        var purchaseOrders = calls.stream().filter(c -> c.step().id().equals("purchase-orders")).findFirst().orElseThrow();
        if (!purchaseOrders.parentKeys().equals(List.of(7)))
            throw new AssertionError("Parent key was not propagated through the generated relationship.");
        var noParentCalls = Collections.synchronizedList(new ArrayList<CompiledSemanticWorkflow.OperationCall>());
        CompiledSemanticWorkflow.execute(catalog, "supplier-risk-review", "host-security-ref", plan.input(),
                Map.of("supplierName", "Missing Supplier"), (ref, workflow, step) -> {}, call -> {
                    noParentCalls.add(call);
                    return List.of();
                }, ForkJoinPool.commonPool());
        if (noParentCalls.size() != 1 || !noParentCalls.getFirst().step().id().equals("supplier"))
            throw new AssertionError("Child reads must be skipped when the parent returns no keys.");
        try {
            CompiledSemanticWorkflow.execute(catalog, "supplier-risk-review", "host-security-ref", plan.input(),
                    Map.of("supplierName", "Northwind Components"), (ref, workflow, step) -> {}, call -> {
                        if (call.step().id().equals("supplier"))
                            return List.of(Map.of("Id", 7, "Name", "Northwind Components", "Country", "NZ"));
                        if (call.step().id().equals("purchase-orders"))
                            return List.of(Map.of("Id", 42, "ExpectedArrival", "2026-12-12")); // missing hidden join field SupplierId
                        return List.of();
                    }, ForkJoinPool.commonPool());
            throw new AssertionError("Missing generated join fields must be rejected.");
        } catch (StitchingException expected) { /* expected */ }
        try {
            CompiledSemanticWorkflow.execute(catalog, "supplier-risk-review", "host-security-ref", plan.input(), Map.of(),
                    (ref, workflow, step) -> {}, call -> List.of(), ForkJoinPool.commonPool());
            throw new AssertionError("Missing required input Evidence must be rejected.");
        } catch (StitchingException expected) { /* expected */ }
        try {
            CompiledSemanticWorkflow.execute(catalog, "supplier-risk-review", "host-security-ref",
                    new CompiledSemanticWorkflow.EvidenceReference("wrong", "1.0.0"), Map.of("supplierName", "x"),
                    (ref, workflow, step) -> {}, call -> List.of(), ForkJoinPool.commonPool());
            throw new AssertionError("Mismatched Evidence contract must be rejected.");
        } catch (StitchingException expected) { /* expected */ }
        System.out.println("CompiledSemanticWorkflowTest: passed");
    }
}
