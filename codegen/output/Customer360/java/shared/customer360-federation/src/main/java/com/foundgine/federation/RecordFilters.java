package com.foundgine.federation;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "invoices with amount over 100", "orders created last month". The grammar covers the whole request or matches nothing,
 * so no word is ever ignored. Mirrors the C# {@code RecordFilters} class.
 */
public final class RecordFilters {
    private RecordFilters() {}

    /** A condition on one published field of a record listing. "@day:-7"-style values are dates relative to asOf. */
    public record FieldFilter(String field, String op, List<String> values) {}

    private static final String VALUE = "\\$?(?<v>[0-9]+(?:\\.[0-9]+)?|[0-9]{4}-[0-9]{2}-[0-9]{2})";
    private static final String[][] COMPARISONS = {
        {"gte", "at least|no less than"}, {"lte", "at most|no more than"}, {"ne", "not equal to|not"},
        {"gt", "greater than|more than|above|over"}, {"lt", "less than|below|under"}, {"eq", "exactly|equal to|equals"}};

    private static Matcher match(String text, String pattern) {
        var m = Pattern.compile(pattern).matcher(text);
        return m.matches() ? m : null;
    }

    /** The conditions in {@code tail} (what follows the record name), or null when it is not fully understood. */
    public static List<FieldFilter> parse(String tail, Definitions.Model model, Definitions.Capability listing) {
        tail = tail.toLowerCase(Locale.ROOT);
        for (var measure : listing.measures()) {
            var property = model.property(measure.property());
            var field = "(?:" + Pattern.quote(words(property.name())) + ")";
            var lead = "(?:(?:with|whose|where) )?(?:the |an? )?" + field + " (?:is )?";
            if (property.type().equals("decimal") || property.type().equals("date")) {
                var range = match(tail, lead + "(?<kind>between|outside) " + VALUE.replace("<v>", "<a>") + " (?:and|to) " + VALUE.replace("<v>", "<b>"));
                if (range != null) {
                    String kind = range.group("kind"), a = range.group("a"), b = range.group("b");
                    // "outside 500 to 100" would match everything, so reversed bounds are not read as "outside".
                    return fits(property.type(), a) && fits(property.type(), b) && !(kind.equals("outside") && reversed(property.type(), a, b))
                            ? List.of(new FieldFilter(measure.name(), kind, List.of(a, b))) : null;
                }
                var parts = tail.split(" and ", -1);
                var found = new ArrayList<FieldFilter>();
                for (var i = 0; i < parts.length; i++) {
                    FieldFilter next = null;
                    for (var c : COMPARISONS) {
                        var m = match(parts[i], (i == 0 ? lead : "") + "(?:" + c[1] + ") " + VALUE);
                        if (m == null) continue;
                        if (fits(property.type(), m.group("v"))) next = new FieldFilter(measure.name(), c[0], List.of(m.group("v")));
                        break;
                    }
                    if (next == null) { found.clear(); break; }
                    found.add(next);
                }
                if (!found.isEmpty()) return found;
            } else {
                // "open or pending" is any of the values; "not open or pending" is none of them.
                var any = match(tail, "(?:with|whose|where) (?:the )?" + field + " (?:is )?(?<not>not )?(?<v>[a-z_]+(?: or [a-z_]+)+)");
                if (any != null) {
                    var values = List.of(any.group("v").split(" or "));
                    return values.stream().anyMatch(v -> v.equals("not") || v.equals("or") || v.equals("and")) ? null
                            : List.of(new FieldFilter(measure.name(), any.group("not") != null ? "nin" : "in", values));
                }
                // A value is one word; "open and closed" asks for both at once, which contradicts reports.
                var text = match(tail, "(?:with|whose|where) (?:the )?" + field + " is (?<not>not )?(?<v>[a-z_]+)(?: and (?<w>[a-z_]+))?");
                if (text != null) {
                    // "not open and closed" has two readings, and "not" as a value is a slip.
                    if ((text.group("not") != null && text.group("w") != null) || "not".equals(text.group("v")) || "not".equals(text.group("w")))
                        return null;
                    var op = text.group("not") != null ? "ne" : "eq";
                    var found = new ArrayList<FieldFilter>();
                    found.add(new FieldFilter(measure.name(), op, List.of(text.group("v"))));
                    if (text.group("w") != null) found.add(new FieldFilter(measure.name(), op, List.of(text.group("w"))));
                    return found;
                }
            }
        }
        var dated = dates(tail, model, listing);
        return dated != null ? dated : select(tail, model, listing);
    }

    /** "invoice amount": every record, showing only its ID and that field. "date" means the only date field. */
    private static List<FieldFilter> select(String tail, Definitions.Model model, Definitions.Capability listing) {
        var named = listing.measures().stream().filter(m -> words(model.property(m.property()).name()).equals(tail)).toList();
        if (named.isEmpty() && tail.equals("date"))
            named = listing.measures().stream().filter(m -> model.property(m.property()).type().equals("date")).toList();
        return named.size() == 1 ? List.of(new FieldFilter(named.get(0).name(), "select", List.of())) : null;
    }

    private static List<FieldFilter> dates(String tail, Definitions.Model model, Definitions.Capability listing) {
        var dates = listing.measures().stream().filter(m -> model.property(m.property()).type().equals("date")).toList();
        if (dates.size() != 1) return null;
        var field = dates.get(0);
        // "due" only means DueDate, "paid" only PaidDate, and the other verbs only an order date.
        var verbs = switch (field.property()) {
            case "DueDate" -> "due";
            case "PaidDate" -> "paid";
            case "OrderDate" -> "created|placed|purchased|ordered";
            default -> null;
        };
        if (verbs == null) return null;
        var head = field.property().equals("DueDate") ? "due " : "(?:(?:" + verbs + ") )?";

        var bound = match(tail, head + "(?<op>before|after) (?<v>[0-9]{4}-[0-9]{2}-[0-9]{2})");
        if (bound != null) return fits("date", bound.group("v"))
                ? List.of(new FieldFilter(field.name(), bound.group("op").equals("before") ? "lt" : "gt", List.of(bound.group("v")))) : null;
        var rolling = match(tail, head + "(?<way>in the last|within|in the next) (?<n>[1-9][0-9]{0,2}) (?<unit>day|month)s?");
        if (rolling != null) {
            var offset = "@" + rolling.group("unit") + ":";
            var forward = rolling.group("way").equals("in the next") || (rolling.group("way").equals("within") && field.property().equals("DueDate"));
            return between(field.name(), forward ? "@day:0" : offset + "-" + rolling.group("n"), forward ? offset + rolling.group("n") : "@day:0");
        }
        var calendar = match(tail, head + "(?<which>last|this|next) (?<unit>week|month|year)");
        if (calendar == null) return null;
        var shift = switch (calendar.group("which")) { case "last" -> "-1"; case "next" -> "1"; default -> "0"; };
        var unit = calendar.group("unit");
        return between(field.name(), "@" + unit + "Start:" + shift, "@" + unit + "End:" + shift);
    }

    private static List<FieldFilter> between(String field, String from, String to) {
        return List.of(new FieldFilter(field, "between", List.of(from, to)));
    }

    private static String words(String property) { return property.replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(Locale.ROOT); }

    private static boolean fits(String type, String value) {
        try {
            if (type.equals("date")) LocalDate.parse(value); else new BigDecimal(value);
            return true;
        } catch (DateTimeException | NumberFormatException e) { return false; }
    }

    private static boolean reversed(String type, String a, String b) {
        return type.equals("date") ? a.compareTo(b) > 0 : new BigDecimal(a).compareTo(new BigDecimal(b)) > 0;
    }

    /** True when no record could satisfy every condition, which is more likely a slip than a question. */
    public static boolean contradicts(List<FieldFilter> filters) {
        for (var name : filters.stream().map(FieldFilter::field).distinct().toList()) {
            var field = filters.stream().filter(f -> f.field().equals(name)).toList();
            if (field.stream().filter(f -> f.op().equals("eq")).map(f -> f.values().get(0)).distinct().count() > 1) return true;
            BigDecimal low = null, high = null;
            for (var f : field) {
                if (f.values().isEmpty()) continue;
                if (List.of("eq", "gt", "gte", "between").contains(f.op()) && number(f.values().get(0)) != null)
                    low = low == null ? number(f.values().get(0)) : low.max(number(f.values().get(0)));
                var top = f.values().get(f.op().equals("between") ? 1 : 0);
                if (List.of("eq", "lt", "lte", "between").contains(f.op()) && number(top) != null)
                    high = high == null ? number(top) : high.min(number(top));
            }
            if (low == null || high == null) continue;
            var order = low.compareTo(high);
            if (order > 0 || (order == 0 && field.stream().anyMatch(f -> f.op().equals("gt") || f.op().equals("lt")))) return true;
        }
        return false;
    }

    private static BigDecimal number(String value) {
        try { return new BigDecimal(value); } catch (NumberFormatException e) { return null; }
    }

    private static LocalDate resolve(String value, LocalDate asOf) {
        if (!value.startsWith("@")) return LocalDate.parse(value);
        var parts = value.substring(1).split(":");
        var n = Integer.parseInt(parts[1]);
        var monday = asOf.minusDays(asOf.getDayOfWeek().getValue() - 1);
        var month = asOf.withDayOfMonth(1);
        return switch (parts[0]) {
            case "day" -> asOf.plusDays(n);
            case "month" -> asOf.plusMonths(n);
            case "weekStart" -> monday.plusWeeks(n);
            case "weekEnd" -> monday.plusWeeks(n).plusDays(6);
            case "monthStart" -> month.plusMonths(n);
            case "monthEnd" -> month.plusMonths(n + 1).minusDays(1);
            case "yearStart" -> LocalDate.of(asOf.getYear() + n, 1, 1);
            case "yearEnd" -> LocalDate.of(asOf.getYear() + n, 12, 31);
            default -> throw new IllegalArgumentException("unknown relative date " + value);
        };
    }

    /** Rejects a filter from a remote caller that is malformed, before any row is read. */
    static void validate(FieldFilter f, String type, String asOf) {
        var count = switch (String.valueOf(f.op())) { case "select" -> 0; case "between", "outside" -> 2; case "eq", "ne", "gt", "gte", "lt", "lte" -> 1; default -> -1; };
        var ordered = type.equals("decimal") || type.equals("date");
        var list = "in".equals(f.op()) || "nin".equals(f.op()); // two or more text values
        if (f.values() == null || (list ? ordered || f.values().size() < 2
                : count < 0 || f.values().size() != count || (!ordered && !f.op().equals("eq") && !f.op().equals("ne") && !f.op().equals("select"))))
            throw new IllegalArgumentException("invalid filter on '" + f.field() + "'");
        for (var value : f.values()) {
            if (value == null) throw new IllegalArgumentException("invalid filter on '" + f.field() + "'");
            try {
                if (type.equals("date")) resolve(value, LocalDate.parse(asOf));
                else if (type.equals("decimal")) new BigDecimal(value);
            } catch (DateTimeException | NumberFormatException | ArrayIndexOutOfBoundsException e) {
                throw new IllegalArgumentException("invalid filter value on '" + f.field() + "'");
            }
        }
    }

    /** A missing value matches nothing, "ne" and "outside" included. */
    static boolean matches(FieldFilter f, String type, String actual, String asOf) {
        if (f.op().equals("select")) return true;
        if (actual == null) return false;
        java.util.function.IntUnaryOperator compare = i -> switch (type) {
            case "decimal" -> new BigDecimal(actual).compareTo(new BigDecimal(f.values().get(i)));
            case "date" -> LocalDate.parse(actual).compareTo(resolve(f.values().get(i), LocalDate.parse(asOf)));
            default -> actual.compareToIgnoreCase(f.values().get(i));
        };
        if (f.op().equals("in") || f.op().equals("nin"))
            return f.values().stream().anyMatch(actual::equalsIgnoreCase) == f.op().equals("in");
        return switch (f.op()) {
            case "eq" -> compare.applyAsInt(0) == 0;
            case "ne" -> compare.applyAsInt(0) != 0;
            case "gt" -> compare.applyAsInt(0) > 0;
            case "gte" -> compare.applyAsInt(0) >= 0;
            case "lt" -> compare.applyAsInt(0) < 0;
            case "lte" -> compare.applyAsInt(0) <= 0;
            case "between" -> compare.applyAsInt(0) >= 0 && compare.applyAsInt(1) <= 0;
            case "outside" -> compare.applyAsInt(0) < 0 || compare.applyAsInt(1) > 0;
            default -> throw new IllegalArgumentException("unknown filter op " + f.op());
        };
    }
}
