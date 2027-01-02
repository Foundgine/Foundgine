package com.foundgine.federation;

import com.foundgine.workflow.IntentComposition;
import com.foundgine.workflow.IntentDomainMetadata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns one natural-language intent into a federated plan:
 * subject resolution through the integration contract, per-requirement grounding against the available domains'
 * published vocabulary, then compilation with the shared IntentComposition planner. It never authorizes or executes.
 */
public final class Planner {
    private Planner() {}

    public static final double MINIMUM_SCORE = 0.20;
    public static final double MINIMUM_MARGIN = 0.05;
    /** A requirement that splits into two parts, each grounding this strongly to a different capability, hides a dropped condition. */
    public static final double SPLIT_MINIMUM_SCORE = 0.35;
    static final int SPLIT_MINIMUM_TOKENS = 2;

    public record Step(String id, String domain, String capability, String version, String requirement,
                       List<String> dependsOn, List<String> requiredClaims, String metadataFingerprint, boolean excluded, boolean alternative) {
        public Step(String id, String domain, String capability, String version, String requirement,
                       List<String> dependsOn, List<String> requiredClaims, String metadataFingerprint, boolean excluded) {
            this(id, domain, capability, version, requirement, dependsOn, requiredClaims, metadataFingerprint, excluded, false);
        }}
    public record Option(String domain, String capability, String description, double score) {}
    public record Clarification(String requirementId, String text, List<Option> options) {}
    public record Result(String status, String message, String intentFingerprint, String workflow,
                         List<Step> steps, List<Clarification> clarifications, boolean any, boolean records, List<RecordFilters.FieldFilter> filters, ThresholdCondition threshold, Summary summary) {
        public Result(String status, String message, String intentFingerprint, String workflow, List<Step> steps,
                      List<Clarification> clarifications, boolean any, boolean records, List<RecordFilters.FieldFilter> filters, ThresholdCondition threshold) {
            this(status, message, intentFingerprint, workflow, steps, clarifications, any, records, filters, threshold, null);
        }
        public Result(String status, String message, String intentFingerprint, String workflow, List<Step> steps,
                      List<Clarification> clarifications, boolean any, boolean records, List<RecordFilters.FieldFilter> filters) {
            this(status, message, intentFingerprint, workflow, steps, clarifications, any, records, filters, null);
        }
        public Result(String status, String message, String intentFingerprint, String workflow, List<Step> steps,
                      List<Clarification> clarifications, boolean any, boolean records) {
            this(status, message, intentFingerprint, workflow, steps, clarifications, any, records, List.of());
        }
        /** {@code any}: a subject matches when at least one condition holds ("or"), instead of all of them. */
        public boolean planned() { return status.equals("PLANNED"); }
    }

    public static Result plan(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w, String intent, Set<String> availableDomains) {
        var denied = Phrasing.denied(w, intent);
        if (denied != null) return denied;
        var computed = computed(f, w, intent, availableDomains);
        if (computed != null) return computed;
        var rewritten = Phrasing.rewritten(f, w, intent, availableDomains);
        if (rewritten != null) return rewritten;
        var counted = counted(f, w, intent, availableDomains);
        if (counted != null) return counted;
        var absent = absent(f, w, intent, availableDomains);
        if (absent != null) return absent;
        var amounts = amounts(f, w, intent, availableDomains);
        if (amounts != null) return amounts;
        var either = eitherValue(f, w, intent, availableDomains);
        if (either != null) return either;
        var grouped = grouped(f, w, intent, availableDomains);
        if (grouped != null) return grouped;
        var result = planRequest(f, w, intent, availableDomains);
        // "high or medium risk": when an alternative is not published by itself, the "or" may join values, so ask.
        if (result.status().equals("UNSUPPORTED") && Lexicon.negation(intent) == null && Lexicon.segment(intent).disjunctive())
            return outcome("NEEDS_CLARIFICATION", "Not every alternative ('or') is a published condition; restate them as separate requests.",
                    result.intentFingerprint(), w, List.of());
        // A refused request with a word that has no published meaning is asked about. Asking runs nothing.
        var question = result.status().equals("UNSUPPORTED") && Lexicon.negation(intent) == null ? question(intent) : null;
        if (question != null) return outcome("NEEDS_CLARIFICATION", question, result.intentFingerprint(), w, List.of());
        var ask = result.status().equals("UNSUPPORTED") ? Phrasing.question(intent) : null;
        if (ask != null) return outcome("NEEDS_CLARIFICATION", ask, result.intentFingerprint(), w, List.of());
        return result;
    }

    /** A number worked out from a step's rows: "count" or "average" over a listing, or "perSubject" for every subject. */
    public record Summary(String op, String stepId, String measure, String field) {}

    private static Result summed(Result plan, String intent, ThresholdCondition threshold, Summary summary) {
        return new Result(plan.status(), plan.message(), sha256(intent), plan.workflow(), plan.steps(), plan.clarifications(),
                plan.any(), plan.records(), plan.filters(), threshold, summary);
    }

    // A few fixed wordings that ask for a number, or whether a name is there. Anything else falls through unchanged.
    private static Result computed(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, Set<String> availableDomains) {
        if (intent == null || intent.isBlank() || intent.length() > 2000) return null;
        var text = intent.strip().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ").replaceAll("[.?!]+\\z", "")
                .replaceFirst("\\A(?:(?:show|list|find|get)(?: me)? )?(?:all )?", "");

        if (text.matches("(?:the )?number of customer tickets")) {
            var listed = planRequest(f, w, "customer tickets", availableDomains);
            return listed.planned() && listed.records()
                    ? summed(listed, intent, null, new Summary("count", listed.steps().get(0).id(), null, "Count")) : null;
        }
        if (text.matches("(?:the )?average invoice amount")) {
            var listed = planRequest(f, w, "invoices", availableDomains);
            return listed.planned() && listed.records()
                    ? summed(listed, intent, null, new Summary("average", listed.steps().get(0).id(), "Amount", "AverageAmount")) : null;
        }
        if (text.matches("customer (?:purchase|order) count")) {
            var plan = planRequest(f, w, "customers with orders", availableDomains);
            if (!plan.planned() || plan.records() || plan.steps().size() != 2) return null;
            var step = plan.steps().get(1);
            var count = f.domain(step.domain()).capability(step.capability()).measures().stream()
                    .filter(m -> m.kind().equals("count")).findFirst().orElse(null);
            return count == null ? null : summed(plan, intent, null, new Summary("perSubject", step.id(), count.name(), count.name()));
        }
        // "customer lifetime value": a value the subject's own domain publishes for every customer. The claim check decides who reads it.
        var own = java.util.regex.Pattern.compile("customers? (?:name and )?(?<field>[a-z]+(?: [a-z]+){0,2})").matcher(text);
        if (own.matches() && availableDomains.contains(w.subjectDomain())) {
            var domain = f.domain(w.subjectDomain());
            var subject = domain.capability(w.subjectCapability()).model();
            var found = domain.capabilities().stream().filter(c -> c.kind().equals("filter") && c.model().equals(subject) && c.where().isEmpty()
                    && c.measures().stream().anyMatch(m -> m.kind().equals("value")
                            && m.name().replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(java.util.Locale.ROOT).equals(own.group("field")))).toList();
            var plan = found.size() == 1 ? planRequest(f, w, "customers", availableDomains) : null;
            if (plan != null && plan.planned()) {
                var capability = found.get(0);
                var steps = new java.util.ArrayList<>(plan.steps());
                steps.add(new Step("r1", domain.name(), capability.name(), capability.version(), own.group("field"), List.of("subject"),
                        capability.requiredClaims(), domain.fingerprint(), false));
                return new Result("PLANNED", "Published value.", sha256(intent), w.name(), List.copyOf(steps), List.of(), false, false);
            }
        }
        // Sorting, grouping and deriving are not supported. The refusal still names what would have been read, so a
        // caller who may not read that field is denied rather than told about the operation.
        var over = java.util.regex.Pattern.compile("(?:(?:order|sort|rank) customers by|count customers (?:per|by)|(?:derive|calculate|compute) an? [a-z]+ from(?: customers?)?) (?<field>[a-z]+(?: [a-z]+){0,2})").matcher(text);
        if (over.matches()) {
            var field = over.group("field");
            var found = new java.util.ArrayList<java.util.Map.Entry<String, String>>();
            for (var name : w.domains()) {
                if (!availableDomains.contains(name)) continue;
                for (var c : f.domain(name).capabilities())
                    if (c.kind().equals("filter") && c.measures().stream().anyMatch(m -> m.kind().equals("value")
                            && m.name().replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(java.util.Locale.ROOT).equals(field)))
                        found.add(java.util.Map.entry(name, c.name()));
            }
            var plan = found.size() == 1 ? planRequest(f, w, "customers", availableDomains) : null;
            if (plan == null || !plan.planned()) return null;
            var domain = f.domain(found.get(0).getKey());
            var capability = domain.capability(found.get(0).getValue());
            var steps = new java.util.ArrayList<>(plan.steps());
            steps.add(new Step("r1", domain.name(), capability.name(), capability.version(), field, List.of("subject"),
                    capability.requiredClaims(), domain.fingerprint(), false));
            return new Result("UNSUPPORTED", "Sorting, grouping and deriving values are not supported.", sha256(intent), w.name(),
                    List.copyOf(steps), List.of(), false, false);
        }
        var each = java.util.regex.Pattern.compile("count (?<what>invoices|orders|tickets|payments|billing accounts) (?:per|for each) customer").matcher(text);
        if (each.matches()) {
            var plan = planRequest(f, w, "customers with " + each.group("what"), availableDomains);
            if (!plan.planned() || plan.records() || plan.steps().size() != 2) return null;
            var step = plan.steps().get(1);
            var capability = f.domain(step.domain()).capability(step.capability());
            // A filtered capability would count only some of the records.
            var count = !capability.where().isEmpty() ? null : capability.measures().stream()
                    .filter(m -> m.kind().equals("count")).findFirst().orElse(null);
            return count == null ? null : summed(plan, intent, null, new Summary("perSubject", step.id(), count.name(), count.name()));
        }
        var name = java.util.regex.Pattern.compile("customers (?:whose name is|with a name that is) (?<state>missing|present)").matcher(text);
        if (name.matches()) {
            var plan = planRequest(f, w, "customers", availableDomains);
            return plan.planned() && !plan.records() && plan.steps().size() == 1 ? summed(plan, intent,
                    new ThresholdCondition(plan.steps().get(0).id(), "Name", name.group("state"), java.math.BigDecimal.ZERO, null), null) : null;
        }
        return null;
    }

    /** Keeps only subjects whose number from one step compares as asked; with {@code per}, the number is measure / per. */
    public record ThresholdCondition(String stepId, String measure, String op, java.math.BigDecimal number, String per) {}

    private static final java.util.regex.Pattern COUNT = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) (?<q>at least|more than|exactly|multiple) ?(?<n>[0-9]{1,6}|one|two|three|four|five|six|seven|eight|nine|ten)? (?<what>invoice|order|support ticket|ticket|payment|billing account)s?[.?!]?$");

    // "fewer than" and "at most" are left out: a customer with none is absent from the lookup and would be missed.
    private static Result counted(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, Set<String> availableDomains) {
        if (intent == null || intent.length() > 2000) return null;
        var match = COUNT.matcher(intent.strip().toLowerCase(java.util.Locale.ROOT));
        if (!match.matches()) return null;
        var quantifier = match.group("q");
        var number = match.group("n");
        if (quantifier.equals("multiple") != (number == null)) return null;
        var index = number == null ? -1 : List.of("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten").indexOf(number);
        var n = number == null ? 1 : index >= 0 ? index + 1 : Integer.parseInt(number);
        var op = quantifier.equals("at least") ? "gte" : quantifier.equals("exactly") ? "eq" : "gt";
        if (n == 0 && !op.equals("gt")) return null;
        var plan = planRequest(f, w, "customers with " + match.group("what") + "s", availableDomains);
        if (!plan.planned() || plan.any() || plan.records() || plan.steps().size() != 2 || plan.steps().get(1).excluded()) return null;
        // "at least one" is plain "with": no count to apply, so durable runs can still execute it.
        if ((op.equals("gte") && n == 1) || (op.equals("gt") && n == 0))
            return new Result(plan.status(), plan.message(), sha256(intent), plan.workflow(), plan.steps(), plan.clarifications(), false, false, List.of());
        var step = plan.steps().get(1);
        var capability = f.domain(step.domain()).capability(step.capability());
        var count = !capability.where().isEmpty() ? null
                : capability.measures().stream().filter(m -> m.kind().equals("count")).findFirst().orElse(null);
        return count == null ? null : new Result(plan.status(), plan.message(), sha256(intent), plan.workflow(), plan.steps(),
                plan.clarifications(), false, false, List.of(), new ThresholdCondition(step.id(), count.name(), op, java.math.BigDecimal.valueOf(n), null));
    }

    private static final java.util.regex.Pattern ABSENT = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:where no (?<what>invoice|order|payment|ticket) exists|who (?:have )?never (?<bought>purchased|ordered))[.?!]?$");

    // Two fixed ways of saying "customers without x"; the fingerprint stays that of the caller's own words.
    private static Result absent(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, Set<String> availableDomains) {
        if (intent == null || intent.length() > 2000) return null;
        var match = ABSENT.matcher(intent.strip().toLowerCase(java.util.Locale.ROOT));
        if (!match.matches()) return null;
        var records = match.group("bought") != null ? "orders" : match.group("what") + "s";
        var plan = planRequest(f, w, "customers without " + records, availableDomains);
        return !plan.planned() ? null : new Result(plan.status(), plan.message(), sha256(intent), plan.workflow(), plan.steps(),
                plan.clarifications(), plan.any(), plan.records(), plan.filters());
    }

    private static final java.util.regex.Pattern AVERAGE = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers whose average invoice(?: amount)? (?:exceeds|is over|is more than) (?<n>[0-9]{1,12}(?:\\.[0-9]{1,2})?)[.?!]?$");
    private static final java.util.regex.Pattern TOTAL = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers whose total (?:settled )?payments (?:exceed|are over|are more than) (?<n>[0-9]{1,12}(?:\\.[0-9]{1,2})?)[.?!]?$");

    // Only "more than": a customer with no records is absent from the lookup, so "less than" would miss them.
    private static Result amounts(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, Set<String> availableDomains) {
        if (intent == null || intent.length() > 2000) return null;
        var text = intent.strip().toLowerCase(java.util.Locale.ROOT);
        var match = AVERAGE.matcher(text);
        var average = match.matches();
        if (!average) {
            match = TOTAL.matcher(text);
            if (!match.matches()) return null;
        }
        var plan = planRequest(f, w, "customers with " + (average ? "invoices" : "settled payments"), availableDomains);
        if (!plan.planned() || plan.any() || plan.records() || plan.steps().size() != 2 || plan.steps().get(1).excluded()) return null;
        var step = plan.steps().get(1);
        var capability = f.domain(step.domain()).capability(step.capability());
        var sum = capability.measures().stream().filter(m -> m.kind().equals("sum")).findFirst().orElse(null);
        var per = !average ? null : capability.measures().stream().filter(m -> m.kind().equals("count")).findFirst().orElse(null);
        if (sum == null || (average && per == null)) return null;
        return new Result(plan.status(), plan.message(), sha256(intent), plan.workflow(), plan.steps(), plan.clarifications(), false, false, List.of(),
                new ThresholdCondition(step.id(), sum.name(), "gt", new java.math.BigDecimal(match.group("n")), per == null ? null : per.name()));
    }

    private static final java.util.regex.Pattern EITHER = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) (?<a>[a-z]+) or (?<b>[a-z]+) (?<record>[a-z]+)[.?!]?$");
    private static final java.util.regex.Pattern GROUP_FIRST = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) \\((?<group>[a-z ]+ or [a-z ]+)\\) and (?<rest>[a-z ]+)[.?!]?$");
    private static final java.util.regex.Pattern GROUP_LAST = java.util.regex.Pattern.compile("^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) (?<rest>[a-z ]+) and \\((?<group>[a-z ]+ or [a-z ]+)\\)[.?!]?$");

    // "open or pending tickets" is answered only by a capability whose one predicate is exactly that set of values.
    private static Result eitherValue(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, Set<String> availableDomains) {
        if (intent == null || intent.length() > 2000) return null;
        var match = EITHER.matcher(intent.strip().toLowerCase(java.util.Locale.ROOT));
        if (!match.matches()) return null;
        var values = java.util.stream.Stream.of(match.group("a"), match.group("b")).distinct().toList();
        if (values.size() != 2) return null;
        var record = wholeName(match.group("record"));
        var found = w.domains().stream().filter(availableDomains::contains).map(f::domain)
                .flatMap(d -> d.capabilities().stream().filter(c -> c.kind().equals("filter") && c.where().size() == 1
                        && c.where().get(0).op().equals("in") && c.where().get(0).values().size() == 2 && c.where().get(0).values().containsAll(values)
                        && d.models().stream().anyMatch(m -> m.name().equals(c.model()) && m.aliases().stream().anyMatch(a -> wholeName(a.value()).equals(record))))
                        .map(c -> java.util.Map.entry(d, c)))
                .toList();
        if (found.size() != 1) return null;
        var plan = planRequest(f, w, "customers", availableDomains);
        if (!plan.planned() || plan.steps().size() != 1) return null;
        var domain = found.get(0).getKey();
        var capability = found.get(0).getValue();
        var steps = new ArrayList<>(plan.steps());
        steps.add(new Step("r1", domain.name(), capability.name(), capability.version(), values.get(0) + " or " + values.get(1) + " " + record,
                List.of("subject"), capability.requiredClaims(), domain.fingerprint(), false));
        return new Result(plan.status(), "One capability covers both values.", sha256(intent), plan.workflow(), List.copyOf(steps), List.of(), false, false);
    }

    // Brackets say how "and" and "or" group, so the two parts are planned separately and joined.
    private static Result grouped(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, Set<String> availableDomains) {
        if (intent == null || intent.length() > 2000) return null;
        var text = intent.strip().toLowerCase(java.util.Locale.ROOT);
        var match = GROUP_FIRST.matcher(text);
        if (!match.matches()) {
            match = GROUP_LAST.matcher(text);
            if (!match.matches()) return null;
        }
        var all = planRequest(f, w, "customers with " + match.group("rest"), availableDomains);
        var any = planRequest(f, w, "customers with " + match.group("group"), availableDomains);
        if (!all.planned() || all.any() || all.records() || all.steps().size() < 2) return null;
        if (!any.planned() || !any.any() || any.records() || any.steps().stream().anyMatch(Step::excluded)) return null;
        var joined = new ArrayList<>(all.steps());
        any.steps().stream().skip(1).forEach(s -> joined.add(new Step(s.id(), s.domain(), s.capability(), s.version(), s.requirement(),
                s.dependsOn(), s.requiredClaims(), s.metadataFingerprint(), false, true)));
        if (joined.size() > w.maxSteps() || joined.stream().map(s -> s.domain() + "." + s.capability()).distinct().count() != joined.size()) return null;
        var steps = java.util.stream.IntStream.range(0, joined.size()).mapToObj(i -> {
            var s = joined.get(i);
            return i == 0 ? s : new Step("r" + i, s.domain(), s.capability(), s.version(), s.requirement(), s.dependsOn(), s.requiredClaims(),
                    s.metadataFingerprint(), s.excluded(), s.alternative());
        }).toList();
        return new Result(all.status(), all.message(), sha256(intent), all.workflow(), steps, List.of(), false, false);
    }

    private static final String[][] UNDEFINED = {
        {"\\bstop(ped)? buying\\b", "Do you mean no purchases for some period (say how long), or a high churn risk?"},
        {"\\bpoor history\\b", "Do you mean payment history or support history?"},
        {"\\baccount problems\\b", "Do you mean churn risk, overdue invoices or open tickets?"},
        {"\\bsupport volume\\b", "Say what to measure (count, amount or status) and over what period."},
        {"\\bdifferent statuses\\b", "Say which statuses should differ."},
        {"\\bopen (records|status)\\b", "Do you mean invoices, orders or tickets?"},
        {"\\boutstanding transactions\\b", "Do you mean invoices, payments or orders?"},
        {"\\binvoice balance\\b", "No balance field is published. Do you mean invoice amounts, and for which invoices?"},
        {"\\b(customer|active|inactive|outstanding) accounts?\\b", "Do you mean customers or billing accounts, and what should be true of them?"},
        {"\\baccount identifier\\b", "Do you mean the billing account ID or the customer number?"},
        {"\\bcustomer-related records\\b", "Which records: customers, invoices, orders or tickets?"},
        {"\\b(recent|recently)\\b", "Say what period counts as recent, such as the last 30 days."},
        {"\\bpreviously active\\b", "Say what counts as active, and over what period."},
        {"\\b(frequent|frequently|many)\\b", "Say how many, and over what period."},
        {"\\b(high|significant) (debt|payment volume)\\b", "Say what amount counts."},
        {"\\bold (orders|invoices|tickets)\\b", "Say how old, such as older than 90 days."}
    };

    private static String question(String intent) {
        var text = intent.toLowerCase(java.util.Locale.ROOT);
        if (!java.util.regex.Pattern.compile("\\b(customers?|accounts?|invoices?|tickets?|orders?|open)\\b").matcher(text).find()
                || java.util.regex.Pattern.compile("\\b(revenue|lifetime value|credit|profit|account balance|products?|interactions?|value)\\b").matcher(text).find()) return null;
        for (var u : UNDEFINED)
            if (java.util.regex.Pattern.compile(u[0]).matcher(text).find()) return u[1] + " Not every definition can be run yet.";
        return null;
    }

    static Result planRequest(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w, String intent, Set<String> availableDomains) {
        if (intent == null || intent.isBlank() || intent.length() > 2000) throw new IllegalArgumentException("intent must be 1-2000 characters");
        var fingerprint = sha256(intent);
        // "amount no more than 100" is a comparison, not an exclusion, so a fully understood record filter is read first.
        var filtered = filteredListing(f, w, intent, fingerprint, availableDomains);
        if (filtered != null) return filtered;
        var exclusions = Lexicon.negation(intent) == null ? null : Lexicon.exclusions(intent);
        if (exclusions != null && exclusions.status() != null)
            return outcome(exclusions.status(), exclusions.message(), fingerprint, w, List.of());
        var segments = exclusions == null ? Lexicon.segment(intent) : exclusions.segments();
        Set<Integer> excluded = exclusions == null ? Set.of() : exclusions.excluded();
        if (segments.clauses().isEmpty()) return outcome("UNSUPPORTED", "No subject was found in the request.", fingerprint, w, List.of());

        var domains = w.domains().stream().filter(availableDomains::contains).map(f::domain).toList();
        var identity = f.identity(w.subjectIdentity());
        if (!availableDomains.contains(w.subjectDomain()))
            return outcome("UNSUPPORTED", "The " + identity.name() + " owner domain '" + w.subjectDomain() + "' is not available.", fingerprint, w, List.of());

        // 0. A request that only names one kind of record lists those records, when its domain publishes a listing.
        var listing = exclusions == null ? recordListing(f, w, intent, segments.clauses(), domains) : null;
        if (listing != null)
            return new Result("PLANNED", "Record listing.", fingerprint, w.name(), List.of(listing), List.of(), false, true);

        // 1. Subject: longest leading phrase of the first clause that names a model anchored to the workflow identity.
        var first = Coverage.withoutRecordPrefix(segments.clauses().get(0));
        int subjectLength = 0;
        var subjectIdentities = new LinkedHashSet<String>();
        var nonIdentityMatch = false;
        var subjectModels = new java.util.HashSet<String>();
        for (int k = Math.min(3, first.size()); k >= 1 && subjectLength == 0; k--) {
            var phrase = Lexicon.normalize(String.join(" ", first.subList(0, k).stream().map(Lexicon.Token::raw).toList()));
            // A trailing stop word belongs to the condition: "customers at risk" is the subject "customers" and "at risk".
            if (phrase.isEmpty() || Lexicon.normalize(first.get(k - 1).raw()).isEmpty()) continue;
            for (var d : domains) for (var m : d.models()) {
                boolean named = Lexicon.normalize(m.name()).equals(phrase)
                        || m.aliases().stream().anyMatch(a -> Lexicon.normalize(a.value()).equals(phrase));
                if (!named) continue;
                subjectLength = k;
                var anchored = f.identities().stream().filter(i -> {
                    var a = i.anchors().stream().filter(anchor -> anchor.domain().equals(d.name())).findFirst().orElse(null);
                    return a != null && a.model().equals(m.name()) && a.version().equals(m.version());
                }).map(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedIdentity::name).toList();
                subjectModels.add(d.name() + "." + m.name());
                if (anchored.isEmpty()) nonIdentityMatch = true; else subjectIdentities.addAll(anchored);
            }
        }
        if (subjectLength == 0) {
            // A near-miss is asked about, never corrected: nothing runs on a guessed word.
            // An underscore marks an identifier ("cust_id"), not a slip of the keyboard.
            var suggestion = intent.indexOf('_') >= 0 ? null : Coverage.suggestion(first, domains);
            if (suggestion != null)
                return outcome("NEEDS_CLARIFICATION", "Did you mean '" + suggestion + "'?", fingerprint, w, List.of());
        }
        if (subjectLength == 0)
            return outcome("UNSUPPORTED", "The request does not name a " + identity.name() + " in any available domain vocabulary.", fingerprint, w, List.of());
        if (subjectIdentities.size() > 1)
            return outcome("NEEDS_CLARIFICATION", "The subject names more than one shared identity: " + subjectIdentities + ".", fingerprint, w, List.of());
        if (subjectIdentities.isEmpty() || !subjectIdentities.contains(w.subjectIdentity()))
            return outcome("UNSUPPORTED", "Workflow '" + w.name() + "' answers questions about " + identity.name()
                    + (nonIdentityMatch ? "; the subject is a domain record, not the shared identity." : "."), fingerprint, w, List.of());

        // 2. Untrusted proposal with exact source spans, validated by the shared composer contract.
        var requirements = new ArrayList<IntentComposition.Requirement>();
        requirements.add(Lexicon.requirement("subject", intent, first.subList(0, subjectLength), List.of()));
        var filterClauses = new ArrayList<List<Lexicon.Token>>();
        if (first.size() > subjectLength) filterClauses.add(first.subList(subjectLength, first.size()));
        filterClauses.addAll(segments.clauses().subList(1, segments.clauses().size()));
        // "customer records" and "customers and customers" add no condition to the subject.
        var subjectNoun = Lexicon.normalize(String.join(" ", first.subList(0, subjectLength).stream().map(Lexicon.Token::raw).toList()));
        filterClauses.removeIf(clause -> Coverage.addsNothing(clause, subjectNoun));
        // An excluded condition that was dropped above would run the request without its negation.
        if (!filterClauses.stream().map(clause -> clause.get(0).start()).collect(java.util.stream.Collectors.toSet()).containsAll(excluded))
            return outcome("UNSUPPORTED", "A negated condition names nothing that can be excluded.", fingerprint, w, List.of());
        for (int i = 0; i < filterClauses.size(); i++)
            requirements.add(Lexicon.requirement("r" + (i + 1), intent, filterClauses.get(i), List.of("subject")));
        // "a or b or c" is supported. Mixing "or" with "and" or commas has two readings, so it is asked about.
        var any = segments.disjunctive();
        if (any && !Lexicon.onlyAlternatives(intent, filterClauses))
            return outcome("NEEDS_CLARIFICATION", "Alternatives ('or') cannot be combined with other conditions; restate them as separate requests.", fingerprint, w, List.of());
        IntentComposition.validate(new IntentComposition.Proposal(intent, requirements));
        var filters = requirements.subList(1, requirements.size());
        if (filters.size() + 1 > w.maxSteps())
            return outcome("UNSUPPORTED", "The request needs more than " + w.maxSteps() + " steps.", fingerprint, w, List.of());

        var subject = String.join(" ", first.subList(0, subjectLength).stream().map(Lexicon.Token::raw).toList());
        // "orders with returns" names orders and "customer invoices" may mean either, so neither is answered with customers.
        var customer = w.subjectDomain() + "." + f.domain(w.subjectDomain()).capability(w.subjectCapability()).model();
        var rest = wholeName(String.join(" ", first.subList(subjectLength, first.size()).stream().map(Lexicon.Token::raw).toList()));
        var otherRecord = !subjectModels.contains(customer) ? subject : !rest.isEmpty() && domains.stream().anyMatch(d -> d.models().stream().anyMatch(m ->
                !(d.name() + "." + m.name()).equals(customer) && m.aliases().stream().anyMatch(a -> wholeName(a.value()).equals(rest))))
                ? String.join(" ", first.stream().map(Lexicon.Token::raw).toList()) : null;
        var ambiguousSubject = otherRecord != null
                // A published question about these words ("customer accounts") says more than the general one.
                ? outcome("NEEDS_CLARIFICATION", java.util.Objects.requireNonNullElse(question(otherRecord),
                        "Do you want the '" + otherRecord + "' records or the customers? Ask for the records by name alone "
                        + "(they cannot be filtered yet), or start with 'customers with'."), fingerprint, w, List.of())
                : Coverage.isAmbiguousSubject(subject, domains)
                ? outcome("NEEDS_CLARIFICATION", "'" + subject + "' names more than one kind of record; say which you mean.", fingerprint, w, List.of())
                : null;

        var owner = f.domain(w.subjectDomain());
        var subjectCapability = owner.capability(w.subjectCapability());
        var steps = new ArrayList<Step>();
        steps.add(new Step("subject", owner.name(), subjectCapability.name(), subjectCapability.version(), requirements.get(0).text(),
                List.of(), subjectCapability.requiredClaims(), owner.fingerprint(), false));
        if (filters.isEmpty()) return ambiguousSubject != null ? ambiguousSubject
                : new Result("PLANNED", "Subject only.", fingerprint, w.name(), List.copyOf(steps), List.of(), false, false);

        // 3. Grounding against each available domain's own published vocabulary.
        var documents = domains.stream().map(Definitions::metadata).toList();
        var normalized = filters.stream().map(r -> Lexicon.normalize(r.text())).toList();
        var grounding = IntentDomainMetadata.ground(normalized, documents, MINIMUM_SCORE, 0, 20);
        var clarifications = new ArrayList<Clarification>();
        var unsupported = new ArrayList<String>();
        var matches = new ArrayList<IntentDomainMetadata.Candidate>();
        for (int i = 0; i < filters.size(); i++) {
            var services = grounding.requirements().get(i).candidates().stream().filter(c -> c.kind().equals("service"))
                    .sorted(Comparator.comparingDouble(IntentDomainMetadata.Candidate::score).reversed()
                            .thenComparing(IntentDomainMetadata.Candidate::domain).thenComparing(IntentDomainMetadata.Candidate::name)).toList();
            if (services.isEmpty() || services.get(0).score() < MINIMUM_SCORE) { unsupported.add("'" + filters.get(i).text() + "'"); continue; }
            matches.add(services.get(0));
            double top = services.get(0).score();
            var close = services.stream().filter(c -> top - c.score() < MINIMUM_MARGIN).toList();
            // Do not ask which capability was meant when none of them covers what was said.
            var words = normalized.get(i);
            if (close.size() > 1 && close.stream().allMatch(c -> Coverage.unknownWord(words, f.domain(c.domain()), f.domain(c.domain()).capability(c.name())) != null)) {
                unsupported.add("'" + filters.get(i).text() + "'");
                continue;
            }
            if (close.size() > 1)
                clarifications.add(new Clarification(filters.get(i).id(), filters.get(i).text(), close.stream().map(c -> new Option(c.domain(), c.name(),
                        f.domain(c.domain()).capability(c.name()).description(), c.score())).toList()));
        }
        if (!unsupported.isEmpty())
            return outcome("UNSUPPORTED", "No available domain publishes a capability for " + String.join(", ", unsupported) + ".", fingerprint, w, List.of());
        if (!clarifications.isEmpty())
            return outcome("NEEDS_CLARIFICATION", "Some requirements match more than one domain capability.", fingerprint, w, clarifications);

        // 3b. A clause without a separator ("overdue invoices open support issues") grounds to one capability and the other
        // condition would be dropped silently, so a clause that splits into two strong, different capabilities is rejected.
        for (int i = 0; i < filters.size(); i++) {
            if (hidesSecondCondition(normalized.get(i), documents))
                return outcome("NEEDS_CLARIFICATION", "'" + filters.get(i).text() + "' appears to contain more than one condition; separate them with 'and'.",
                        fingerprint, w, List.of());
        }

        // 3c. Grounding scores partial matches, so the words it did not match, or a qualifier the request never said, would
        // be lost. Every word must belong to the matched capability's vocabulary, and a bare fragment of a phrase is ambiguous.
        for (int i = 0; i < filters.size(); i++) {
            var domain = f.domain(matches.get(i).domain());
            var capability = domain.capability(matches.get(i).name());
            var unknown = Coverage.unknownWord(normalized.get(i), domain, capability);
            if (unknown != null)
                return outcome("UNSUPPORTED", "No available domain publishes a capability for '" + filters.get(i).text() + "' ('" + unknown + "' is not covered).",
                        fingerprint, w, List.of());
            if (Coverage.isFragment(filters.get(i).text(), domain, capability))
                return outcome("NEEDS_CLARIFICATION", "'" + filters.get(i).text() + "' is only part of what '" + capability.name() + "' answers; say which you mean.",
                        fingerprint, w, List.of());
            // "purchase orders": both halves name one record, so this is a compound nobody published, not a condition on it.
            // The same goes for a record's own name straight after the subject ("purchase" + "orders").
            boolean adjacent = i == 0 && first.size() > subjectLength;
            if (subjectModels.contains(domain.name() + "." + capability.model())
                    && (!Coverage.hasWholePhrase(filters.get(i).text(), capability) || (adjacent && capability.where().isEmpty())))
                return outcome("UNSUPPORTED", "No available domain publishes a capability for '" + subject + " " + filters.get(i).text() + "'.", fingerprint, w, List.of());
        }

        if (ambiguousSubject != null) return ambiguousSubject;

        // 4. Compile with the shared composer over the normalized grounding view (spans point into that view).
        var view = new StringBuilder();
        var viewRequirements = new ArrayList<IntentComposition.Requirement>();
        for (int i = 0; i < filters.size(); i++) {
            if (i > 0) view.append(" | ");
            int start = view.length();
            view.append(normalized.get(i));
            viewRequirements.add(new IntentComposition.Requirement(filters.get(i).id(), normalized.get(i), start, view.length(), List.of()));
        }
        var composed = IntentComposition.compose(new IntentComposition.Proposal(view.toString(), viewRequirements), documents,
                MINIMUM_SCORE, MINIMUM_MARGIN);
        if (!composed.executable()) return outcome(composed.status(), composed.message(), fingerprint, w, List.of());
        var seen = new java.util.HashMap<String, Boolean>();
        for (var s : composed.plan().steps()) {
            var capability = s.businessService();
            var filter = filters.stream().filter(r -> r.id().equals(s.id())).findFirst().orElseThrow();
            boolean exclude = excluded.contains(filter.sourceStart());
            var earlier = seen.putIfAbsent(s.domain() + "." + capability, exclude);
            if (earlier != null && earlier != exclude)
                return outcome("NEEDS_CLARIFICATION", "'" + filter.text() + "' is both required and excluded.", fingerprint, w, List.of());
            if (earlier != null) continue; // two phrasings of the same capability run once
            var text = filter.text();
            steps.add(new Step(s.id(), s.domain(), capability, s.version(), text, List.of("subject"), s.requiredClaims(), s.metadataFingerprint(), exclude));
        }
        return new Result("PLANNED", "Every requirement grounds to exactly one domain capability.", fingerprint, w.name(), List.copyOf(steps), List.of(), any, false);
    }

    /**
     * The listing step when every clause is a name of the same single model. A name shared by two models, or by the
     * workflow's subject, is left to the subject rules so that it is still asked about or answered as before.
     */
    private static Step recordListing(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, List<List<Lexicon.Token>> clauses, List<Definitions.Domain> domains) {
        var named = new LinkedHashSet<java.util.Map.Entry<String, String>>();
        for (var clause : clauses) {
            var phrase = wholeName(String.join(" ", clause.stream().map(Lexicon.Token::raw).toList()));
            var matches = domains.stream().flatMap(d -> d.models().stream()
                    .filter(m -> !phrase.isEmpty() && (wholeName(m.name()).equals(phrase)
                            || m.aliases().stream().anyMatch(a -> wholeName(a.value()).equals(phrase))))
                    .map(m -> java.util.Map.entry(d.name(), m.name()))).toList();
            // "customer tickets" are tickets: a leading name of the workflow's subject only says whose records these are.
            var owner = f.domain(w.subjectDomain()).capability(w.subjectCapability()).model();
            for (var k = 1; matches.isEmpty() && k < clause.size(); k++) {
                var prefix = wholeName(String.join(" ", clause.subList(0, k).stream().map(Lexicon.Token::raw).toList()));
                var rest = wholeName(String.join(" ", clause.subList(k, clause.size()).stream().map(Lexicon.Token::raw).toList()));
                if (f.domain(w.subjectDomain()).models().stream().noneMatch(m -> m.name().equals(owner)
                        && m.aliases().stream().anyMatch(a -> wholeName(a.value()).equals(prefix)))) continue;
                matches = domains.stream().flatMap(d -> d.models().stream()
                        .filter(m -> m.aliases().stream().anyMatch(a -> wholeName(a.value()).equals(rest)))
                        .map(m -> java.util.Map.entry(d.name(), m.name()))).toList();
            }
            if (matches.size() != 1) return null;
            named.add(matches.get(0));
        }
        if (named.size() != 1) return null;
        var match = named.iterator().next();
        var domain = f.domain(match.getKey());
        var subject = f.domain(w.subjectDomain()).capability(w.subjectCapability());
        if (domain.name().equals(w.subjectDomain()) && match.getValue().equals(subject.model())) return null;
        return domain.capabilities().stream().filter(c -> c.kind().equals("records") && c.model().equals(match.getValue())).findFirst()
                .map(c -> new Step("records", domain.name(), c.name(), c.version(), intent, List.of(), c.requiredClaims(), domain.fingerprint(), false))
                .orElse(null);
    }

    private static Result filteredListing(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w,
            String intent, String fingerprint, Set<String> availableDomains) {
        if (!availableDomains.contains(w.subjectDomain())) return null;
        var words = java.util.Arrays.stream(intent.strip().replaceAll("[.?!]+$", "").split("\\s+"))
                .dropWhile(x -> Lexicon.FILLER.contains(x.toLowerCase(java.util.Locale.ROOT))).toList();
        var domains = w.domains().stream().filter(availableDomains::contains).map(f::domain).toList();
        // Longest record name first, so "billing account" wins over a shorter name inside it.
        for (var k = words.size() - 1; k > 0; k--) {
            var name = String.join(" ", words.subList(0, k));
            var step = recordListing(f, w, name, List.of(Lexicon.tokens(name)), domains);
            if (step == null) continue;
            var domain = f.domain(step.domain());
            var capability = domain.capability(step.capability());
            var filters = RecordFilters.parse(String.join(" ", words.subList(k, words.size())), domain.model(capability.model()), capability);
            if (filters == null) continue;
            if (RecordFilters.contradicts(filters))
                return outcome("NEEDS_CLARIFICATION", "No record can meet all of those conditions; say which you mean.", fingerprint, w, List.of());
            var listing = new Step(step.id(), step.domain(), step.capability(), step.version(), intent, List.of(), step.requiredClaims(),
                    step.metadataFingerprint(), false);
            return new Result("PLANNED", "Filtered record listing.", fingerprint, w.name(), List.of(listing), List.of(), false, true, filters);
        }
        return null;
    }

    // Unlike normalize this drops no words: "product return" must not become "product".
    static String wholeName(String text) {
        return String.join(" ", Lexicon.tokens(text).stream().map(t -> Lexicon.singular(t.lower())).toList());
    }

    private static boolean hidesSecondCondition(String normalized, List<IntentDomainMetadata.Document> documents) {
        var tokens = normalized.isEmpty() ? new String[0] : normalized.split(" ");
        if (tokens.length < 2 * SPLIT_MINIMUM_TOKENS) return false;
        var parts = new ArrayList<String>();
        for (int k = SPLIT_MINIMUM_TOKENS; k <= tokens.length - SPLIT_MINIMUM_TOKENS; k++) {
            parts.add(String.join(" ", java.util.Arrays.copyOfRange(tokens, 0, k)));
            parts.add(String.join(" ", java.util.Arrays.copyOfRange(tokens, k, tokens.length)));
        }
        var grounding = IntentDomainMetadata.ground(parts, documents, 0, 0, 20);
        for (int k = 0; k < parts.size(); k += 2) {
            var left = topService(grounding.requirements().get(k).candidates());
            var right = topService(grounding.requirements().get(k + 1).candidates());
            if (left != null && right != null && left.score() >= SPLIT_MINIMUM_SCORE && right.score() >= SPLIT_MINIMUM_SCORE
                    && !(left.domain().equals(right.domain()) && left.name().equals(right.name()))) return true;
        }
        return false;
    }

    private static IntentDomainMetadata.Candidate topService(List<IntentDomainMetadata.Candidate> candidates) {
        return candidates.stream().filter(c -> c.kind().equals("service"))
                .min(Comparator.comparingDouble(IntentDomainMetadata.Candidate::score).reversed()
                        .thenComparing(IntentDomainMetadata.Candidate::domain).thenComparing(IntentDomainMetadata.Candidate::name)).orElse(null);
    }

    static Result outcome(String status, String message, String fingerprint, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w, List<Clarification> c) {
        return new Result(status, message, fingerprint, w.name(), List.of(), List.copyOf(c), false, false);
    }

    static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
