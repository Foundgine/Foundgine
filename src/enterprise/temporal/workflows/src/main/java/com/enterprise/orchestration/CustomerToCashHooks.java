package com.enterprise.orchestration;

import com.enterprise.orchestration.plan.PlanError;
import com.enterprise.orchestration.plan.PlanHooks;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Binds the {@code cash.*} hooks of the CustomerToCashWorkflow plan (crm/definition/workflows/customer-to-cash.yaml) to the
 * rules of the handwritten C# workflow (CustomerToCashWorkflow.cs): start validation, the buffered fulfilment events, version
 * deduplication per entity and the completion gate. Hooks are pure: every piece of workflow state they need arrives in the
 * arguments and every change comes back in the result, so the plan owns the state. A rule violation is returned as its message
 * (blank means valid). The C# worker needs a counterpart of this class once the C# interpreter exists.
 */
public final class CustomerToCashHooks implements PlanHooks {
    private static final Set<String> SHIPMENT = Set.of("Packed", "Shipped", "InTransit", "Delivered", "Cancelled");
    private static final Set<String> INVOICE = Set.of("Issued", "PartiallyPaid", "Paid", "Overdue", "Void");
    private static final Set<String> PAYMENT = Set.of("Received", "Reconciled", "Reversed");

    @Override
    public Object call(String hook, Object args) {
        return switch (hook) {
            case "cash.validateStart" -> validateStart(args);
            case "cash.javaWorkflowId" -> javaWorkflowId(map(args, "args"));
            case "cash.enqueue" -> enqueue(map(args, "args"));
            case "cash.apply" -> apply(map(args, "args"));
            default -> throw new PlanError("No hook '" + hook + "' is registered");
        };
    }

    // ---- start ----

    private static String validateStart(Object args) {
        if (!(args instanceof Map<?, ?> in) || !(in.get("quote") instanceof Map<?, ?> q) || !isOne(in.get("schemaVersion")) || !isOne(q.get("schemaVersion")))
            return "Only customer-to-cash contract schema version 1 is supported.";
        if (blank(in.get("tenantId")) || !in.get("tenantId").equals(q.get("tenantId")))
            return "Tenant identity is missing or inconsistent across the workflow contract.";
        if (!same(in.get("quoteId"), q.get("quoteId")) || !same(in.get("opportunityId"), q.get("opportunityId"))
                || !same(in.get("crmCustomerId"), q.get("crmCustomerId")) || !Objects.equals(in.get("correlationId"), q.get("correlationId")))
            return "The parent and quote contract identifiers must match.";
        return "";
    }

    private static String javaWorkflowId(Map<?, ?> a) {
        return "QuoteToOrder:" + a.get("tenantId") + ":" + number(a.get("quoteId")).toBigInteger();
    }

    // ---- signals ----

    /** pending plus the event, unless it lacks its id or a positive version (such a signal is dropped, as in the C# handler). */
    private static List<Object> enqueue(Map<?, ?> a) {
        var kind = String.valueOf(a.get("kind"));
        var event = a.get("event");
        var out = new ArrayList<Object>(list(a.get("pending"), "pending"));
        if (!(event instanceof Map<?, ?> e)) return out;
        var idField = switch (kind) {
            case "shipment" -> "erpShipmentId";
            case "invoice" -> "erpInvoiceId";
            case "payment" -> "erpPaymentId";
            default -> throw new PlanError("Unknown fulfilment event kind '" + kind + "'");
        };
        if (!blank(e.get(idField)) && number(e.get("version")).signum() > 0) {
            var item = new LinkedHashMap<String, Object>();
            item.put("kind", kind);
            item.put("event", event);
            out.add(item);
        }
        return out;
    }

    /**
     * Applies the first pending event. Returns {error, pending, shipments, invoices, payments, complete}; on error the state
     * comes back unchanged and the event is not consumed.
     */
    private static Map<String, Object> apply(Map<?, ?> a) {
        var pending = new ArrayList<Object>(list(a.get("pending"), "pending"));
        var shipments = copy(a.get("shipments"));
        var invoices = copy(a.get("invoices"));
        var payments = copy(a.get("payments"));
        if (pending.isEmpty()) throw new PlanError("cash.apply needs a pending event");
        var item = map(pending.get(0), "pending event");
        var kind = String.valueOf(item.get("kind"));
        var e = map(item.get("event"), "event");
        var error = identity(a, e);
        if (error.isEmpty()) error = switch (kind) {
            case "shipment" -> record(shipments, e, "erpShipmentId", SHIPMENT, "Shipment", true);
            case "invoice" -> record(invoices, e, "erpInvoiceId", INVOICE, "Invoice", validInvoice(e));
            case "payment" -> record(payments, e, "erpPaymentId", PAYMENT, "Payment", validPayment(e));
            default -> throw new PlanError("Unknown fulfilment event kind '" + kind + "'");
        };
        var out = new LinkedHashMap<String, Object>();
        if (!error.isEmpty()) {
            out.put("error", error);
            out.put("pending", pending);
            out.put("shipments", copy(a.get("shipments")));
            out.put("invoices", copy(a.get("invoices")));
            out.put("payments", copy(a.get("payments")));
            out.put("complete", false);
            return out;
        }
        pending.remove(0);
        out.put("error", "");
        out.put("pending", pending);
        out.put("shipments", shipments);
        out.put("invoices", invoices);
        out.put("payments", payments);
        out.put("complete", complete(shipments, invoices, payments));
        return out;
    }

    private static String identity(Map<?, ?> a, Map<?, ?> e) {
        return Objects.equals(a.get("tenantId"), e.get("tenantId")) && Objects.equals(a.get("erpOrderId"), e.get("erpOrderId"))
                ? "" : "ERP fulfilment event tenant/order identity is invalid.";
    }

    private static boolean validInvoice(Map<?, ?> e) {
        return !blank(e.get("number")) && number(e.get("total")).signum() >= 0 && !blank(e.get("issuedAt")) && !String.valueOf(e.get("issuedAt")).startsWith("0001-01-01");
    }

    private static boolean validPayment(Map<?, ?> e) {
        return !blank(e.get("erpInvoiceId")) && number(e.get("amount")).signum() >= 0;
    }

    /** Validates, then stores the event unless a newer or equal version is already held. Returns the error, if any. */
    @SuppressWarnings("unchecked")
    private static String record(Map<String, Object> held, Map<?, ?> e, String idField, Set<String> statuses, String what, boolean fieldsOk) {
        var id = e.get(idField);
        if (blank(id) || !fieldsOk || number(e.get("version")).compareTo(BigDecimal.ONE) < 0 || !statuses.contains(String.valueOf(e.get("status"))))
            return what + " event fields or status are invalid.";
        var old = held.get(String.valueOf(id));
        if (old instanceof Map<?, ?> o && number(o.get("version")).compareTo(number(e.get("version"))) >= 0) return "";
        held.put(String.valueOf(id), (Map<String, Object>) e);
        return "";
    }

    /** Shipments, invoices and payments all present; every shipment Delivered; every invoice Paid and covered by reconciled payments. */
    private static boolean complete(Map<String, Object> shipments, Map<String, Object> invoices, Map<String, Object> payments) {
        if (shipments.isEmpty() || invoices.isEmpty() || payments.isEmpty()) return false;
        for (var s : shipments.values()) if (!"Delivered".equals(((Map<?, ?>) s).get("status"))) return false;
        for (var i : invoices.values()) if (!"Paid".equals(((Map<?, ?>) i).get("status"))) return false;
        for (var i : invoices.values()) {
            var invoice = (Map<?, ?>) i;
            var reconciled = BigDecimal.ZERO;
            for (var p : payments.values()) {
                var payment = (Map<?, ?>) p;
                if (Objects.equals(payment.get("erpInvoiceId"), invoice.get("erpInvoiceId")) && "Reconciled".equals(payment.get("status")))
                    reconciled = reconciled.add(number(payment.get("amount")));
            }
            if (reconciled.compareTo(number(invoice.get("total"))) < 0) return false;
        }
        return true;
    }

    // ---- values ----

    private static boolean blank(Object v) { return v == null || (v instanceof String s && s.isBlank()); }

    private static boolean isOne(Object v) { return v instanceof Number n && number(n).compareTo(BigDecimal.ONE) == 0; }

    private static boolean same(Object a, Object b) { return a instanceof Number x && b instanceof Number y && number(x).compareTo(number(y)) == 0; }

    private static BigDecimal number(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal d) return d;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        throw new PlanError("expected a number but found " + v);
    }

    private static Map<?, ?> map(Object v, String what) {
        if (v instanceof Map<?, ?> m) return m;
        throw new PlanError(what + ": expected an object");
    }

    private static List<?> list(Object v, String what) {
        if (v instanceof List<?> l) return l;
        throw new PlanError(what + ": expected an array");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copy(Object v) {
        return new LinkedHashMap<>(v == null ? Map.of() : (Map<String, Object>) map(v, "state"));
    }
}
