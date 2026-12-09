package com.enterprise.orchestration;

import com.enterprise.orchestration.plan.PlanError;
import com.enterprise.orchestration.plan.PlanHooks;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Binds the {@code negotiation.*} hooks of the BotNegotiationWorkflow plan (crm/definition/workflows/bot-negotiation.yaml)
 * to {@link NegotiationRules}. Plan values are JSON (maps, lists, decimals); this class only converts them to the
 * contract records and back, so the protocol rules stay in one place. Hooks are pure: no I/O, no clock, no randomness.
 * A rule violation is returned as its message (blank means valid) so the plan decides how the workflow fails.
 */
public final class NegotiationHooks implements PlanHooks {
    @Override
    public Object call(String hook, Object args) {
        return switch (hook) {
            case "negotiation.validateStart" -> validateStart(args);
            case "negotiation.actorOf" -> NegotiationRules.actorOf(integer(args, "turn"));
            case "negotiation.validate" -> validate(map(args, "args"));
            case "negotiation.append" -> append(map(args, "args"));
            case "negotiation.outcome" -> outcome(map(args, "args"));
            default -> throw new PlanError("No hook '" + hook + "' is registered");
        };
    }

    private static String validateStart(Object args) {
        if (args == null) return "The start request is required";
        try {
            NegotiationRules.validateStart(start(map(args, "start")));
            return "";
        } catch (NegotiationRules.ProtocolViolation e) {
            return e.getMessage();
        }
    }

    private static String validate(Map<?, ?> a) {
        try {
            NegotiationRules.validate(a.get("message") == null ? null : message(a.get("message")), integer(a.get("turn"), "turn"),
                    messages(a.get("history")));
            return "";
        } catch (NegotiationRules.ProtocolViolation e) {
            return e.getMessage();
        }
    }

    private static List<Object> append(Map<?, ?> a) {
        var out = new ArrayList<Object>(list(a.get("history"), "history"));
        out.add(a.get("message"));
        return out;
    }

    /** null while the conversation continues; otherwise {status, lines, total, reason}. */
    private static Map<String, Object> outcome(Map<?, ?> a) {
        var o = NegotiationRules.outcome(messages(a.get("history")), integer(a.get("maxTurns"), "maxTurns"));
        if (o == null) return null;
        var out = new LinkedHashMap<String, Object>();
        out.put("status", o.status());
        out.put("lines", o.lines().stream().map(NegotiationHooks::lineJson).toList());
        out.put("total", o.total());
        out.put("reason", o.reason());
        return out;
    }

    private static Map<String, Object> lineJson(Contracts.BotLine l) {
        var m = new LinkedHashMap<String, Object>();
        m.put("sku", l.sku());
        m.put("quantity", BigDecimal.valueOf(l.quantity()));
        m.put("unitPrice", l.unitPrice());
        return m;
    }

    private static Contracts.BotNegotiationStart start(Map<?, ?> m) {
        return new Contracts.BotNegotiationStart(integer(m.get("schemaVersion"), "schemaVersion"), string(m.get("tenantId")),
                string(m.get("correlationId")), string(m.get("negotiationId")), integer(m.get("crmCustomerId"), "crmCustomerId"),
                integer(m.get("maxTurns"), "maxTurns"), brief(m.get("brief")));
    }

    private static Contracts.Brief brief(Object v) {
        if (v == null) return null;
        var m = map(v, "brief");
        var lines = m.get("lines") == null ? null : list(m.get("lines"), "brief.lines").stream().map(NegotiationHooks::briefLine).toList();
        return new Contracts.Brief(string(m.get("note")), lines);
    }

    private static Contracts.BriefLine briefLine(Object v) {
        var m = map(v, "brief line");
        return new Contracts.BriefLine(string(m.get("sku")), integer(m.get("quantity"), "quantity"),
                integer(m.get("minQuantity"), "minQuantity"), decimal(m.get("maxUnitPrice")));
    }

    private static List<Contracts.BotMessage> messages(Object v) {
        return list(v, "history").stream().map(NegotiationHooks::message).toList();
    }

    private static Contracts.BotMessage message(Object v) {
        var m = map(v, "message");
        var lines = m.get("lines") == null ? null : list(m.get("lines"), "lines").stream().map(NegotiationHooks::line).toList();
        return new Contracts.BotMessage(integer(m.get("schemaVersion"), "schemaVersion"), string(m.get("from")),
                integer(m.get("turn"), "turn"), string(m.get("intent")), lines, string(m.get("message")));
    }

    private static Contracts.BotLine line(Object v) {
        var m = map(v, "line");
        return new Contracts.BotLine(string(m.get("sku")), integer(m.get("quantity"), "quantity"), decimal(m.get("unitPrice")));
    }

    private static Map<?, ?> map(Object v, String what) {
        if (v instanceof Map<?, ?> m) return m;
        throw new PlanError(what + ": expected an object");
    }

    private static List<?> list(Object v, String what) {
        if (v instanceof List<?> l) return l;
        throw new PlanError(what + ": expected an array");
    }

    private static String string(Object v) { return v == null ? null : v.toString(); }

    private static BigDecimal decimal(Object v) {
        if (v == null) return null;
        if (v instanceof BigDecimal d) return d;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        throw new PlanError("expected a number but found " + v);
    }

    private static int integer(Object v, String what) {
        if (v == null) return 0;
        if (v instanceof Number n) return decimal(n).intValue();
        throw new PlanError(what + ": expected a number");
    }
}
