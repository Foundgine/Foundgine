package com.foundgine.samples.supplychain.simple.yaml;

import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.providers.storage.inmemory.*;
import com.foundgine.samples.supplychain.simple.yaml.OpenIntentService.Caller;
import com.foundgine.samples.supplychain.simple.yaml.OpenIntentService.WriteSession;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/** The business scenarios, on in-memory storage (no database). The C# sample runs the same list. */
public final class BusinessScenarios {
    private static final Caller SALES = new Caller("sam", "acme", "Sales");
    private static final Caller VIEWER = new Caller("vic", "acme", "Viewer");
    private static final Caller STOCK = new Caller("wes", "acme", "Warehouse");
    private static final Caller OTHER = new Caller("olga", "globex", "Sales");

    public record Result(String name, boolean passed, String detail) {}

    private BusinessScenarios() {}

    public static List<Result> run() {
        var metadata = OpenIntentService.buildMetadata();
        var data = new InMemoryDataSet();
        row(metadata, data, "Customer", Map.of("Id", 1, "Name", "Aroha", "Email", "a@acme.test", "TenantId", "acme"));
        row(metadata, data, "Customer", Map.of("Id", 2, "Name", "Bruno", "Email", "b@globex.test", "TenantId", "globex"));
        row(metadata, data, "Order", Map.of("Id", 10, "CustomerId", 1, "Status", "Pending", "Total", BigDecimal.ZERO, "TenantId", "acme"));
        row(metadata, data, "Order", Map.of("Id", 11, "CustomerId", 1, "Status", "Shipped", "Total", new BigDecimal("70"), "TenantId", "acme"));
        row(metadata, data, "Product", Map.of("Id", 5, "Name", "Crate", "Sku", "CR-1", "UnitPrice", new BigDecimal("5"), "SupplierId", 1, "CategoryId", 1, "TenantId", "acme"));

        row(metadata, data, "OrderLine", Map.of("Id", 9, "OrderId", 11, "ProductId", 5, "Quantity", 14, "UnitPrice", new BigDecimal("5"), "TenantId", "acme"));

        var service = new OpenIntentService(new InMemoryCompiler(metadata, data),
                new InMemoryExecutionProvider(metadata, data),
                () -> new WriteSession(new InMemoryMutationExecutionProvider(metadata, data), null), metadata);
        var results = new ArrayList<Result>();
        var names = """
                {"rootEntity":"Client","selections":[{"field":"Name"}]}""";

        check(results, "a business synonym finds customers of my company only", () -> read(service, SALES, names), "Aroha");
        check(results, "the same question from another company", () -> read(service, OTHER, names), "Bruno");
        check(results, "a question across related objects", () -> read(service, SALES, """
                {"rootEntity":"Order","selections":[{"field":"Id"},{"relationship":"customer","children":[{"field":"Name"}]}],"filter":{"kind":"field","field":"Status","operator":"Eq","value":"Pending"}}"""), "10,Aroha");
        check(results, "a viewer asks for name and email and gets the name only", () -> read(service, VIEWER, """
                {"rootEntity":"Customer","selections":[{"field":"Name"},{"field":"Email"}]}"""), "Aroha");
        check(results, "sales places an order", () -> write(service, SALES, """
                {"entity":"Purchase","kind":"create","set":{"Id":12,"CustomerId":1,"Status":"Pending"}}"""), "1");
        check(results, "a viewer cannot place an order", () -> write(service, VIEWER, """
                {"entity":"Order","kind":"create","set":{"Id":13,"CustomerId":1,"Status":"Pending"}}"""), "refused");
        check(results, "a request cannot choose the company", () -> write(service, SALES, """
                {"entity":"Order","kind":"create","set":{"Id":14,"CustomerId":1,"Status":"Pending","TenantId":"globex"}}"""), "refused");
        check(results, "an order cannot point at another company's customer", () -> write(service, SALES, """
                {"entity":"Order","kind":"create","set":{"Id":15,"CustomerId":2,"Status":"Pending"}}"""), "refused");
        check(results, "a quantity of zero is rejected", () -> write(service, SALES, """
                {"entity":"LineItem","kind":"create","set":{"Id":1,"OrderId":10,"ProductId":5,"Quantity":0}}"""), "refused");
        check(results, "sales adds an order line", () -> write(service, SALES, """
                {"entity":"LineItem","kind":"create","set":{"Id":1,"OrderId":10,"ProductId":5,"Quantity":2}}"""), "1");
        var total = """
                {"rootEntity":"Order","selections":[{"field":"Total"}],"filter":{"kind":"field","field":"Id","operator":"Eq","value":10}}""";
        check(results, "the price comes from the product and the total follows", () -> read(service, SALES, total), "10");
        check(results, "sales changes the quantity", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"update","set":{"Quantity":3},"where":{"Id":1}}"""), "1");
        check(results, "the total follows the new quantity", () -> read(service, SALES, total), "15");
        check(results, "a caller cannot set a price", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"create","set":{"Id":2,"OrderId":10,"ProductId":5,"Quantity":1,"UnitPrice":0.01}}"""), "refused");
        check(results, "a caller cannot set a total", () -> write(service, SALES, """
                {"entity":"Order","kind":"update","set":{"Total":1},"where":{"Id":10}}"""), "refused");
        check(results, "no line can be added to a shipped order", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"create","set":{"Id":3,"OrderId":11,"ProductId":5,"Quantity":1}}"""), "refused");
        check(results, "a shipped order's line cannot be changed", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"update","set":{"Quantity":1},"where":{"Id":9}}"""), "refused");
        check(results, "a shipped order's line cannot be removed", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"delete","where":{"Id":9}}"""), "refused");
        check(results, "a shipped order cannot be moved to another customer", () -> write(service, SALES, """
                {"entity":"Order","kind":"update","set":{"CustomerId":1},"where":{"Id":11}}"""), "0");
        check(results, "sales removes the order line", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"delete","where":{"Id":1}}"""), "1");
        check(results, "permission to create an order is not permission to delete it", () -> write(service, SALES, """
                {"entity":"Order","kind":"delete","where":{"Id":11}}"""), "refused");
        check(results, "permission to update stock is not permission to create it", () -> write(service, STOCK, """
                {"entity":"Inventory","kind":"create","set":{"Id":1,"ProductId":5,"WarehouseId":1,"Quantity":1}}"""), "refused");
        check(results, "a delete must say what to delete", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"delete"}"""), "refused");
        check(results, "status cannot be edited directly", () -> write(service, SALES, """
                {"entity":"Order","kind":"update","set":{"Status":"Cancelled"},"where":{"Id":11}}"""), "refused");
        check(results, "another company cannot cancel my order", () -> write(service, OTHER, """
                {"action":"cancelOrder","orderId":10}"""), "0");
        check(results, "a shipped order stays shipped", () -> write(service, SALES, """
                {"action":"cancelOrder","orderId":11}"""), "0");
        check(results, "a pending order can be cancelled", () -> write(service, SALES, """
                {"action":"cancelOrder","orderId":10}"""), "1");
        check(results, "the total drops when the line is removed", () -> read(service, SALES, total), "0");
        check(results, "a cancelled order takes no new lines", () -> write(service, SALES, """
                {"entity":"OrderLine","kind":"create","set":{"Id":4,"OrderId":10,"ProductId":5,"Quantity":1}}"""), "refused");
        return results;
    }

    public static void main(String[] args) {
        var results = run();
        results.forEach(r -> System.out.println((r.passed() ? "PASS  " : "FAIL  ") + r.name() + "  [" + r.detail() + "]"));
        if (results.stream().anyMatch(r -> !r.passed())) System.exit(1);
    }

    private static String read(OpenIntentService service, Caller caller, String json) {
        return service.read(caller, json).stream()
                .map(r -> r.values().stream().map(String::valueOf).collect(Collectors.joining(",")))
                .collect(Collectors.joining(";"));
    }

    private static String write(OpenIntentService service, Caller caller, String json) {
        return String.valueOf(service.write(caller, json));
    }

    private static void check(List<Result> results, String name, Supplier<String> run, String expected) {
        String actual;
        try {
            actual = run.get();
        } catch (RuntimeException e) {
            // Only a deliberate "no" counts as a refusal. Any other error is a failure.
            var cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            actual = cause instanceof InvalidIntentException || cause instanceof SecurityException
                    ? "refused" : cause.toString();
        }
        results.add(new Result(name, actual.equals(expected), actual));
    }

    private static void row(MetadataRegistry metadata, InMemoryDataSet data, String entity, Map<String, Object> values) {
        var meta = StreamSupport.stream(metadata.entities().spliterator(), false)
                .filter(e -> e.name().equals(entity)).findFirst().orElseThrow();
        var cells = new HashMap<FieldId, Object>();
        values.forEach((name, value) -> cells.put(meta.effectiveFields().stream()
                .filter(f -> f.name().equals(name)).findFirst().orElseThrow().id(), value));
        data.add(new InMemoryRow(meta.entityId(), cells));
    }
}
