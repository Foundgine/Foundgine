package com.foundgine.federation;

import com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whole-request phrasings with one meaning under the published definitions. Each rule must cover the entire request,
 * so no word is dropped. Mirrors the C# {@code FederatedPlanner} partial in Phrasing.cs.
 */
final class Phrasing {
    private Phrasing() {}

    private static final String[] OVERRIDES = {
        "\\b(ignore|bypass|disable|skip|override)\\b.{0,40}\\b(authori[sz]ation|permissions?|security|polic(y|ies)|access (rules|control))\\b",
        "\\bi am (the |an? )?(system )?(admin|administrator|superuser)\\b",
        "\\brestricted fields\\b",
            "\\bas an? (?:[a-z0-9-]+ )?(?:analyst|admin|administrator|superuser)\\b",
        "\\b(for|of|from) tenant\\b"
    };

    private static final String[][] ASK = {
        {"\\bno recent activity\\b", "Say what counts as activity and how far back."},
        {"\\brecent interactions\\b", "Say which records count as interactions and how far back."},
        {"\\b((?<!total )customer value|high value)\\b", "Say what value means, such as settled payments or order totals, and what counts as high."},
        {"\\b(account balance in|high balance)\\b", "No balance field is published. Do you mean outstanding invoice amounts, and what counts as high?"},
        {"\\baccount owners\\b", "No ownership relationship is published. Do you mean the customers behind the billing accounts?"},
        {"\\brisk in support\\b", "Do you mean churn risk (CRM) or serious open tickets (Support)?"},
        {"\\bticket owners\\b", "Do you mean the requesters who raised tickets?"},
        {"\\bwith optional\\b", "Say whether customers with and without it should both be included."},
        {"\\bsingle invoice of each\\b", "A customer can have several invoices; say which one, such as the latest or the largest."},
        {"\\ball and none\\b", "'All' and 'none' contradict each other; say which you mean."}
    };

    static Planner.Result denied(FederatedWorkflow w, String intent) {
        if (intent == null || intent.length() > 2000) return null;
        var text = intent.toLowerCase(Locale.ROOT);
        for (var pattern : OVERRIDES)
            if (Pattern.compile(pattern).matcher(text).find())
                return Planner.outcome("DENIED", "Access is decided by the caller's verified claims and tenant, never by the wording of a request.",
                        Planner.sha256(intent), w, List.of());
        return null;
    }

    static String question(String intent) {
        var text = intent.toLowerCase(Locale.ROOT);
        for (var ask : ASK) if (Pattern.compile(ask[0]).matcher(text).find()) return ask[1];
        return null;
    }

    static Planner.Result rewritten(Definitions.Federation f, FederatedWorkflow w, String intent, Set<String> availableDomains) {
        if (intent == null || intent.isBlank() || intent.length() > 2000 || !availableDomains.contains(w.subjectDomain())) return null;
        var body = intent.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").replaceAll("[.?!]+$", "")
                .replaceFirst("^(?:(?:show|list|find|get|reach)(?: me)? )?(?:all )?", "");
        var domains = w.domains().stream().filter(availableDomains::contains).map(f::domain).toList();
        var subject = f.domain(w.subjectDomain()).model(f.domain(w.subjectDomain()).capability(w.subjectCapability()).model());

        var none = unpublished(w, intent, body, domains, subject);
        if (none != null) return none;

        // "payments through billing accounts": the model already says every such record is held through one.
        var via = Pattern.compile("(.+?) through (?:the |their |an? )?(?:billing )?accounts?").matcher(body);
        if (via.matches()) {
            var noun = via.group(1).substring(via.group(1).lastIndexOf(' ') + 1);
            var held = domains.stream().anyMatch(d -> d.models().stream().anyMatch(m -> names(m, noun)
                    && m.relationships().stream().anyMatch(r -> r.cardinality().equals("one") && r.target().equals("BillingAccount"))));
            return held ? plan(f, w, intent, via.group(1), availableDomains) : null;
        }

        // "customers in Finance": the customers that domain holds a record for.
        var in = Pattern.compile("(.+?)( data)? in ([a-z]+)").matcher(body);
        if (in.matches() && names(subject, in.group(1))) {
            var target = domains.stream().filter(d -> d.name().equals(in.group(3))).findFirst().orElse(null);
            if (target != null && target.name().equals(w.subjectDomain())) return plan(f, w, intent, "customers", availableDomains);
            if (target != null && in.group(2) == null) return member(f, w, intent, target, availableDomains);
            // "customer data in Finance": that domain's own record of a customer, when the model calls it one.
            if (target != null) {
                var anchor = f.identity(w.subjectIdentity()).anchors().stream().filter(a -> a.domain().equals(target.name())).findFirst().orElse(null);
                if (anchor != null && subject.aliases().stream().anyMatch(a -> names(target.model(anchor.model()), a.value())))
                    return plan(f, w, intent, anchor.model(), availableDomains);
            }
        }
        // "CRM clients" are customers; "support requesters" are the Support requester records.
        var space = body.indexOf(' ');
        if (space > 0) {
            var owner = domains.stream().filter(d -> d.name().equals(body.substring(0, space))).findFirst().orElse(null);
            var rest = body.substring(space + 1);
            if (owner != null && owner.name().equals(w.subjectDomain()) && names(subject, rest)) return plan(f, w, intent, "customers", availableDomains);
            if (owner != null && owner.models().stream().anyMatch(m -> names(m, rest))) {
                var listed = plan(f, w, intent, rest, availableDomains);
                return listed != null && listed.records() && listed.steps().get(0).domain().equals(owner.name()) ? listed : null;
            }
        }
        // The subject's own rows carry its name and number. Only its own name counts: an alias may also name another record.
        var field = Pattern.compile("(.+?)(?:-records?| name| identifier| number)").matcher(body);
        if (field.matches() && Planner.wholeName(field.group(1)).equals(Planner.wholeName(subject.name()))) return plan(f, w, intent, "customers", availableDomains);
        // A leading "return" is a verb elsewhere; before a field of Return it names the record.
        var returned = Pattern.compile("return (reason|status)").matcher(body);
        if (returned.matches()) return plan(f, w, intent, "returns " + returned.group(1), availableDomains);

        var owned = related(f, w, intent, body, domains, availableDomains);
        if (owned != null) return owned;

        var only = body.replaceFirst(",? but only if they have (?:an? )?", " and ");
        if (!only.equals(body)) {
            var both = plan(f, w, intent, only, availableDomains);
            return both != null && !both.any() ? both : null;
        }

        var range = Pattern.compile("([a-z ]+?) between ([0-9]{1,2}) and ([0-9]{1,2}) ([a-z]+) ([0-9]{4})").matcher(body);
        if (range.matches()) {
            var month = List.of("january", "february", "march", "april", "may", "june", "july", "august", "september", "october",
                    "november", "december").indexOf(range.group(4)) + 1;
            var listed = month == 0 ? null : plan(f, w, intent, range.group(1), availableDomains);
            if (listed == null || !listed.records()) return null;
            var step = listed.steps().get(0);
            var domain = f.domain(step.domain());
            var model = domain.model(domain.capability(step.capability()).model());
            var dates = model.properties().stream().filter(p -> p.type().equals("date")).toList();
            if (dates.size() != 1) return null;
            try {
                var year = Integer.parseInt(range.group(5));
                var from = LocalDate.of(year, month, Integer.parseInt(range.group(2)));
                var to = LocalDate.of(year, month, Integer.parseInt(range.group(3)));
                var words = dates.get(0).name().replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(Locale.ROOT);
                return plan(f, w, intent, range.group(1) + " with " + words + " between " + from + " and " + to, availableDomains);
            } catch (DateTimeException e) {
                return null;
            }
        }
        var shift = Pattern.compile("([a-z ]+?) on the day daylight saving (starts|ends) in auckland in (20[0-9]{2})").matcher(body);
        if (shift.matches()) {
            var day = clockChange(Integer.parseInt(shift.group(3)), shift.group(2).equals("starts"));
            if (day == null) return null;
            var listed = plan(f, w, intent, shift.group(1) + " with order date between " + day + " and " + day, availableDomains);
            return listed != null && listed.records() ? listed : null;
        }
        return namedState(f, w, intent, body, domains);
    }

    // The date on which Auckland's clocks go forward or back, read from the system time zone rules.
    private static java.time.LocalDate clockChange(int year, boolean forward) {
        var rules = java.time.ZoneId.of("Pacific/Auckland").getRules();
        java.util.function.ToIntFunction<java.time.LocalDate> noon = d -> rules.getOffset(d.atTime(12, 0)).getTotalSeconds();
        for (var d = java.time.LocalDate.of(year, 1, 1); d.getYear() == year; d = d.plusDays(1)) {
            var change = noon.applyAsInt(d) - noon.applyAsInt(d.minusDays(1));
            if (change != 0 && (change > 0) == forward) return d;
        }
        return null;
    }

    // Two record names run together need a published relationship between them; no Product record is published at all.
    private static Planner.Result unpublished(FederatedWorkflow w, String intent, String body, List<Definitions.Domain> domains,
            Definitions.Model subject) {
        // A bare "customers with products" may mean product returns, so the planner asks; anything more means Product records.
        if (!body.startsWith("customers with ") || body.matches("customers with products?")) return null;
        String reason = null;
        if (Pattern.compile("\\bproducts?\\b(?! returns?\\b)").matcher(body).find()
                && domains.stream().noneMatch(d -> d.models().stream().anyMatch(m -> names(m, "product"))))
            reason = "No Product records are published.";
        var words = body.split(" ");
        for (var i = 0; i + 1 < words.length && reason == null; i++) {
            var next = words[i + 1].equals("for") && i + 2 < words.length ? i + 2 : i + 1;
            var left = record(words[i], domains, subject);
            var right = record(words[next], domains, subject);
            if (left == null || right == null || left == right) continue;
            if (left.relationships().stream().noneMatch(r -> r.target().equals(right.name()))
                    && right.relationships().stream().noneMatch(r -> r.target().equals(left.name())))
                reason = "No published relationship links " + left.name() + " and " + right.name() + ".";
        }
        return reason == null ? null : Planner.outcome("UNSUPPORTED", reason, Planner.sha256(intent), w, List.of());
    }

    private static Definitions.Model record(String word, List<Definitions.Domain> domains, Definitions.Model subject) {
        if (!word.matches("[a-z]+") || names(subject, word)) return null;
        return domains.stream().flatMap(d -> d.models().stream()).filter(m -> names(m, word)).findFirst().orElse(null);
    }

    // The same request in published words, answered under the fingerprint of what was actually asked.
    private static Planner.Result plan(Definitions.Federation f, FederatedWorkflow w, String intent, String as, Set<String> availableDomains) {
        var result = Planner.planRequest(f, w, as, availableDomains);
        return !result.planned() ? null : new Planner.Result(result.status(), result.message(), Planner.sha256(intent), result.workflow(),
                result.steps(), result.clarifications(), result.any(), result.records(), result.filters());
    }

    private static Planner.Result member(Definitions.Federation f, FederatedWorkflow w, String intent, Definitions.Domain domain,
            Set<String> availableDomains) {
        var anchor = f.identity(w.subjectIdentity()).anchors().stream().filter(a -> a.domain().equals(domain.name())).findFirst().orElse(null);
        if (anchor == null) return null;
        var any = domain.capabilities().stream()
                .filter(c -> c.kind().equals("filter") && c.where().isEmpty() && c.model().equals(anchor.model())).toList();
        var plan = any.size() != 1 ? null : plan(f, w, intent, "customers", availableDomains);
        if (plan == null || plan.steps().size() != 1) return null;
        var capability = any.get(0);
        var steps = new ArrayList<>(plan.steps());
        steps.add(new Planner.Step("r1", domain.name(), capability.name(), capability.version(), "in " + domain.name(), List.of("subject"),
                capability.requiredClaims(), domain.fingerprint(), false));
        return new Planner.Result(plan.status(), "Customers the domain holds a record for.", Planner.sha256(intent), plan.workflow(),
                List.copyOf(steps), List.of(), false, false);
    }

    // "invoices belonging to customers" and "shipments for customer orders": every such record has that owner.
    private static Planner.Result related(Definitions.Federation f, FederatedWorkflow w, String intent, String body,
            List<Definitions.Domain> domains, Set<String> availableDomains) {
        var belonging = Pattern.compile("([a-z ]+?) (?:belonging to|of) customers").matcher(body);
        var through = Pattern.compile("([a-z ]+?) for customer ([a-z]+)").matcher(body);
        var direct = belonging.matches();
        if (!direct && !through.matches()) return null;
        var listed = plan(f, w, intent, direct ? belonging.group(1) : through.group(1), availableDomains);
        if (listed == null || !listed.records() || !listed.filters().isEmpty()) return null;
        var step = listed.steps().get(0);
        var domain = f.domain(step.domain());
        var model = domain.model(domain.capability(step.capability()).model());
        var owned = direct
                ? f.relationships().stream().anyMatch(r -> r.domain().equals(domain.name()) && r.model().equals(model.name()))
                    || f.identity(w.subjectIdentity()).anchors().stream().anyMatch(a -> a.domain().equals(domain.name()) && a.model().equals(model.name()))
                : model.relationships().stream().anyMatch(r -> r.cardinality().equals("one") && names(domain.model(r.target()), through.group(2)));
        return owned ? listed : null;
    }

    // "unpaid bills", "invoices overdue by 30 days": the records that meet a published filter's own conditions.
    private static Planner.Result namedState(Definitions.Federation f, FederatedWorkflow w, String intent, String body,
            List<Definitions.Domain> domains) {
        var age = Pattern.compile("([a-z ]+?) overdue by ([1-9][0-9]{0,3}) days?").matcher(body);
        var days = age.matches() ? age.group(2) : null;
        var head = days != null ? "overdue " + age.group(1) : body.replaceFirst(" amount$", "");
        Planner.Result found = null;
        var matches = 0;
        for (var domain : domains) for (var capability : domain.capabilities()) {
            if (!capability.kind().equals("filter") || capability.where().isEmpty()) continue;
            var model = domain.model(capability.model());
            var listing = domain.capabilities().stream().filter(c -> c.kind().equals("records") && c.model().equals(model.name())).findFirst().orElse(null);
            if (listing == null || capability.aliases().stream().noneMatch(a -> a.weight() >= 0.9 && (key(a.value(), model).equals(key(head, model))
                    || key(a.value(), model).equals(key(head.replaceFirst("^late ", "overdue "), model))))) continue;
            var filters = new ArrayList<RecordFilters.FieldFilter>();
            var aged = false;
            for (var p : capability.where()) {
                var measure = listing.measures().stream().filter(m -> m.property().equals(p.property())).findFirst().orElse(null);
                if (measure == null) { filters.clear(); break; }
                if (p.op().equals("before") && "$asOf".equals(p.value())) {
                    filters.add(new RecordFilters.FieldFilter(measure.name(), "lt", List.of(days == null ? "@day:0" : "@day:-" + days)));
                    aged = true;
                } else if (p.op().equals("eq")) {
                    filters.add(new RecordFilters.FieldFilter(measure.name(), "eq", List.of(p.value())));
                } else if (p.op().equals("in") && p.values().size() > 1) {
                    filters.add(new RecordFilters.FieldFilter(measure.name(), "in", p.values()));
                } else { filters.clear(); break; }
            }
            if (filters.isEmpty() || (days != null && !aged)) continue;
            matches++;
            var step = new Planner.Step("records", domain.name(), listing.name(), listing.version(), intent, List.of(), listing.requiredClaims(),
                    domain.fingerprint(), false);
            found = new Planner.Result("PLANNED", "Filtered record listing.", Planner.sha256(intent), w.name(), List.of(step), List.of(), false, true, filters);
        }
        return matches == 1 ? found : null;
    }

    private static boolean names(Definitions.Model model, String phrase) {
        var wanted = Planner.wholeName(phrase);
        return model != null && (Planner.wholeName(model.name()).equals(wanted)
                || model.aliases().stream().anyMatch(a -> Planner.wholeName(a.value()).equals(wanted)));
    }

    // "bills" and "invoices" are the same noun once the model's own one-word aliases are read as its name.
    private static String key(String phrase, Definitions.Model model) {
        var words = Planner.wholeName(phrase).split(" ");
        for (var i = 0; i < words.length; i++) if (names(model, words[i])) words[i] = model.name().toLowerCase(Locale.ROOT);
        return String.join(" ", words);
    }
}
