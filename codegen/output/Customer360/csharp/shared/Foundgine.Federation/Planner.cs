using System.Text.RegularExpressions;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Runtime.Configuration;
using Foundgine.Workflow;

namespace Foundgine.Federation;

public sealed record FederatedStep(string Id, string Domain, string Capability, string Version, string Requirement,
    IReadOnlyList<string> DependsOn, IReadOnlyList<string> RequiredClaims, string MetadataFingerprint, bool Excluded = false, bool Alternative = false);
public sealed record FederatedOption(string Domain, string Capability, string? Description, double Score);
public sealed record FederatedClarification(string RequirementId, string Text, IReadOnlyList<FederatedOption> Options);
/// <summary>Keeps only subjects whose number from one step compares as asked; with <c>Per</c>, the number is Measure / Per.</summary>
public sealed record ThresholdCondition(string StepId, string Measure, string Op, decimal Number, string? Per = null);
/// <summary>A number worked out from a step's rows: "count" or "average" over a listing, or "perSubject" for every subject.</summary>
public sealed record Summary(string Op, string StepId, string? Measure, string Field);
public sealed record FederatedPlan(string Status, string Message, string IntentFingerprint, string Workflow,
    IReadOnlyList<FederatedStep> Steps, IReadOnlyList<FederatedClarification> Clarifications, bool Any = false, bool Records = false, IReadOnlyList<FieldFilter>? Filters = null, ThresholdCondition? Threshold = null, Summary? Summary = null)
{
    public bool Planned => Status == "PLANNED";
}

/// <summary>
/// Turns one natural-language intent into a federated plan: subject resolution through the integration contract,
/// per-requirement grounding against the available domains' published vocabulary, then compilation with the shared
/// <see cref="WorkflowIntentComposer"/>. It never authorizes or executes. Mirrors the Java <c>Planner</c> class.
/// </summary>
public static partial class FederatedPlanner
{
    public const double MinimumScore = 0.20;
    public const double MinimumMargin = 0.05;
    /// <summary>A requirement that splits into two parts, each grounding this strongly to a different capability, hides a dropped condition.</summary>
    public const double SplitMinimumScore = 0.35;
    internal const int SplitMinimumTokens = 2;

    public static FederatedPlan Plan(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (Denied(w, intent) is { } denied) return denied;
        if (Computed(f, w, intent, availableDomains) is { } computed) return computed;
        if (Rewritten(f, w, intent, availableDomains) is { } rewritten) return rewritten;
        if (Counted(f, w, intent, availableDomains) is { } counted) return counted;
        if (Absent(f, w, intent, availableDomains) is { } absent) return absent;
        if (Amounts(f, w, intent, availableDomains) is { } amounts) return amounts;
        if (EitherValue(f, w, intent, availableDomains) is { } either) return either;
        if (Grouped(f, w, intent, availableDomains) is { } grouped) return grouped;
        var result = PlanRequest(f, w, intent, availableDomains);
        // "high or medium risk": when an alternative is not published by itself, the "or" may join values, so ask.
        if (result.Status == "UNSUPPORTED" && FederationLexicon.Negation(intent) is null && FederationLexicon.Segment(intent).Disjunctive)
            return Outcome("NEEDS_CLARIFICATION", "Not every alternative ('or') is a published condition; restate them as separate requests.",
                result.IntentFingerprint, w, []);
        // A refused request with a word that has no published meaning is asked about. Asking runs nothing.
        if (result.Status == "UNSUPPORTED" && FederationLexicon.Negation(intent) is null && Question(intent) is { } question)
            return Outcome("NEEDS_CLARIFICATION", question, result.IntentFingerprint, w, []);
        if (result.Status == "UNSUPPORTED" && UnpublishedQuestion(intent) is { } ask)
            return Outcome("NEEDS_CLARIFICATION", ask, result.IntentFingerprint, w, []);
        return result;
    }

    // A few fixed wordings that ask for a number, or whether a name is there. Anything else falls through unchanged.
    private static FederatedPlan? Computed(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (string.IsNullOrWhiteSpace(intent) || intent.Length > 2000) return null;
        var text = Regex.Replace(Regex.Replace(intent.Trim().ToLowerInvariant(), @"\s+", " "), @"[.?!]+\z", "");
        text = Regex.Replace(text, @"\A(?:(?:show|list|find|get)(?: me)? )?(?:all )?", "");

        if (Regex.IsMatch(text, @"\A(?:the )?number of customer tickets\z"))
        {
            var listed = PlanRequest(f, w, "customer tickets", availableDomains);
            return listed is { Planned: true, Records: true }
                ? listed with { IntentFingerprint = Sha256(intent), Summary = new("count", listed.Steps[0].Id, null, "Count") } : null;
        }
        if (Regex.IsMatch(text, @"\A(?:the )?average invoice amount\z"))
        {
            var listed = PlanRequest(f, w, "invoices", availableDomains);
            return listed is { Planned: true, Records: true }
                ? listed with { IntentFingerprint = Sha256(intent), Summary = new("average", listed.Steps[0].Id, "Amount", "AverageAmount") } : null;
        }
        if (Regex.IsMatch(text, @"\Acustomer (?:purchase|order) count\z"))
        {
            var plan = PlanRequest(f, w, "customers with orders", availableDomains);
            if (!plan.Planned || plan.Records || plan.Steps.Count != 2) return null;
            var count = f.Domain(plan.Steps[1].Domain)!.Capability(plan.Steps[1].Capability)!.Measures.FirstOrDefault(m => m.Kind == "count");
            return count is null ? null
                : plan with { IntentFingerprint = Sha256(intent), Summary = new("perSubject", plan.Steps[1].Id, count.Name, count.Name) };
        }
        // "customer lifetime value": a value the subject's own domain publishes for every customer. The claim check decides who reads it.
        var own = Regex.Match(text, @"\Acustomers? (?:name and )?(?<field>[a-z]+(?: [a-z]+){0,2})\z");
        if (own.Success)
        {
            var subject = f.Domain(w.SubjectDomain)!.Capability(w.SubjectCapability)!.Model;
            var found = availableDomains.Contains(w.SubjectDomain) ? f.Domain(w.SubjectDomain)!.Capabilities.Where(c =>
                c.Kind == "filter" && c.Model == subject && c.Where.Count == 0 && c.Measures.Any(m => m.Kind == "value"
                    && Regex.Replace(m.Name, "(?<=[a-z])(?=[A-Z])", " ").ToLowerInvariant() == own.Groups["field"].Value)).ToArray() : [];
            var plan = found.Length == 1 ? PlanRequest(f, w, "customers", availableDomains) : null;
            if (plan is { Planned: true })
            {
                var step = new FederatedStep("r1", w.SubjectDomain, found[0].Name, found[0].Version, own.Groups["field"].Value,
                    ["subject"], found[0].RequiredClaims, f.Domain(w.SubjectDomain)!.Fingerprint);
                return plan with { Message = "Published value.", IntentFingerprint = Sha256(intent), Steps = [.. plan.Steps, step] };
            }
        }
        // Sorting, grouping and deriving are not supported. The refusal still names what would have been read, so a
        // caller who may not read that field is denied rather than told about the operation.
        var over = Regex.Match(text, @"\A(?:(?:order|sort|rank) customers by|count customers (?:per|by)|(?:derive|calculate|compute) an? [a-z]+ from(?: customers?)?) (?<field>[a-z]+(?: [a-z]+){0,2})\z");
        if (over.Success)
        {
            var found = w.Domains.Where(availableDomains.Contains).Select(d => f.Domain(d)!)
                .SelectMany(d => d.Capabilities.Where(c => c.Measures.Any(m => m.Kind == "value" && c.Kind == "filter"
                    && Regex.Replace(m.Name, "(?<=[a-z])(?=[A-Z])", " ").ToLowerInvariant() == over.Groups["field"].Value))
                    .Select(c => (Domain: d, Capability: c))).ToArray();
            var plan = found.Length == 1 ? PlanRequest(f, w, "customers", availableDomains) : null;
            if (plan is not { Planned: true }) return null;
            var (domain, capability) = found[0];
            var step = new FederatedStep("r1", domain.Name, capability.Name, capability.Version, over.Groups["field"].Value,
                ["subject"], capability.RequiredClaims, domain.Fingerprint);
            return plan with { Status = "UNSUPPORTED", Message = "Sorting, grouping and deriving values are not supported.",
                IntentFingerprint = Sha256(intent), Steps = [.. plan.Steps, step] };
        }
        var each = Regex.Match(text, @"\Acount (?<what>invoices|orders|tickets|payments|billing accounts) (?:per|for each) customer\z");
        if (each.Success)
        {
            var plan = PlanRequest(f, w, "customers with " + each.Groups["what"].Value, availableDomains);
            if (!plan.Planned || plan.Records || plan.Steps.Count != 2) return null;
            // A filtered capability would count only some of the records.
            var capability = f.Domain(plan.Steps[1].Domain)!.Capability(plan.Steps[1].Capability)!;
            var count = capability.Where.Count == 0 ? capability.Measures.FirstOrDefault(m => m.Kind == "count") : null;
            return count is null ? null
                : plan with { IntentFingerprint = Sha256(intent), Summary = new("perSubject", plan.Steps[1].Id, count.Name, count.Name) };
        }
        var name = Regex.Match(text, @"\Acustomers (?:whose name is|with a name that is) (?<state>missing|present)\z");
        if (name.Success)
        {
            var plan = PlanRequest(f, w, "customers", availableDomains);
            return plan.Planned && !plan.Records && plan.Steps.Count == 1
                ? plan with { IntentFingerprint = Sha256(intent), Threshold = new(plan.Steps[0].Id, "Name", name.Groups["state"].Value, 0) } : null;
        }
        return null;
    }

    // "fewer than" and "at most" are left out: a customer with none is absent from the lookup and would be missed.
    private static FederatedPlan? Counted(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (intent.Length > 2000) return null;
        var match = Regex.Match(intent.Trim().ToLowerInvariant(), @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) (?<q>at least|more than|exactly|multiple) ?(?<n>[0-9]{1,6}|one|two|three|four|five|six|seven|eight|nine|ten)? (?<what>invoice|order|support ticket|ticket|payment|billing account)s?[.?!]?$");
        if (!match.Success) return null;
        var (quantifier, number) = (match.Groups["q"].Value, match.Groups["n"].Value);
        if ((quantifier == "multiple") != (number.Length == 0)) return null;
        string[] words = ["one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"];
        var n = quantifier == "multiple" ? 1 : Array.IndexOf(words, number) is var i and >= 0 ? i + 1 : int.Parse(number);
        var op = quantifier switch { "at least" => "gte", "exactly" => "eq", _ => "gt" };
        if (n == 0 && op != "gt") return null;
        var plan = PlanRequest(f, w, "customers with " + match.Groups["what"].Value + "s", availableDomains);
        if (!plan.Planned || plan.Any || plan.Records || plan.Steps.Count != 2 || plan.Steps[1].Excluded) return null;
        // "at least one" is plain "with": no count to apply, so durable runs can still execute it.
        if ((op == "gte" && n == 1) || (op == "gt" && n == 0)) return plan with { IntentFingerprint = Sha256(intent) };
        var capability = f.Domain(plan.Steps[1].Domain)!.Capability(plan.Steps[1].Capability)!;
        var count = capability.Where.Count == 0 ? capability.Measures.FirstOrDefault(m => m.Kind == "count") : null;
        return count is null ? null : plan with { IntentFingerprint = Sha256(intent), Threshold = new(plan.Steps[1].Id, count.Name, op, n) };
    }

    // Two fixed ways of saying "customers without x"; the fingerprint stays that of the caller's own words.
    private static FederatedPlan? Absent(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (intent.Length > 2000) return null;
        var match = Regex.Match(intent.Trim().ToLowerInvariant(), @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:where no (?<what>invoice|order|payment|ticket) exists|who (?:have )?never (?<bought>purchased|ordered))[.?!]?$");
        if (!match.Success) return null;
        var records = match.Groups["bought"].Success ? "orders" : match.Groups["what"].Value + "s";
        var plan = PlanRequest(f, w, "customers without " + records, availableDomains);
        return plan.Planned ? plan with { IntentFingerprint = Sha256(intent) } : null;
    }

    // Only "more than": a customer with no records is absent from the lookup, so "less than" would miss them.
    private static FederatedPlan? Amounts(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (intent.Length > 2000) return null;
        var text = intent.Trim().ToLowerInvariant();
        var average = Regex.Match(text, @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers whose average invoice(?: amount)? (?:exceeds|is over|is more than) (?<n>[0-9]{1,12}(?:\.[0-9]{1,2})?)[.?!]?$");
        var match = average.Success ? average : Regex.Match(text, @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers whose total (?:settled )?payments (?:exceed|are over|are more than) (?<n>[0-9]{1,12}(?:\.[0-9]{1,2})?)[.?!]?$");
        if (!match.Success) return null;
        var plan = PlanRequest(f, w, "customers with " + (average.Success ? "invoices" : "settled payments"), availableDomains);
        if (!plan.Planned || plan.Any || plan.Records || plan.Steps.Count != 2 || plan.Steps[1].Excluded) return null;
        var capability = f.Domain(plan.Steps[1].Domain)!.Capability(plan.Steps[1].Capability)!;
        var sum = capability.Measures.FirstOrDefault(m => m.Kind == "sum");
        var per = average.Success ? capability.Measures.FirstOrDefault(m => m.Kind == "count") : null;
        if (sum is null || (average.Success && per is null)) return null;
        var number = decimal.Parse(match.Groups["n"].Value, System.Globalization.CultureInfo.InvariantCulture);
        return plan with { IntentFingerprint = Sha256(intent), Threshold = new(plan.Steps[1].Id, sum.Name, "gt", number, per?.Name) };
    }

    // "open or pending tickets" is answered only by a capability whose one predicate is exactly that set of values.
    private static FederatedPlan? EitherValue(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (intent.Length > 2000) return null;
        var match = Regex.Match(intent.Trim().ToLowerInvariant(), @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) (?<a>[a-z]+) or (?<b>[a-z]+) (?<record>[a-z]+)[.?!]?$");
        if (!match.Success) return null;
        string[] values = [match.Groups["a"].Value, match.Groups["b"].Value];
        var record = WholeName(match.Groups["record"].Value);
        var found = w.Domains.Where(availableDomains.Contains).Select(d => f.Domain(d)!)
            .SelectMany(d => d.Capabilities.Where(c => c.Kind == "filter" && c.Where.Count == 1 && c.Where[0].Op == "in"
                && values[0] != values[1] && c.Where[0].Values.Count == 2 && values.All(c.Where[0].Values.Contains)
                && d.Models.Any(m => m.Name == c.Model && m.Aliases.Any(a => WholeName(a.Value) == record)))
                .Select(c => (Domain: d, Capability: c))).ToArray();
        if (found.Length != 1) return null;
        var plan = PlanRequest(f, w, "customers", availableDomains);
        if (!plan.Planned || plan.Steps.Count != 1) return null;
        var (domain, capability) = found[0];
        var step = new FederatedStep("r1", domain.Name, capability.Name, capability.Version, $"{values[0]} or {values[1]} {record}",
            ["subject"], capability.RequiredClaims, domain.Fingerprint);
        return plan with { Message = "One capability covers both values.", IntentFingerprint = Sha256(intent), Steps = [.. plan.Steps, step] };
    }

    // Brackets say how "and" and "or" group, so the two parts are planned separately and joined.
    private static FederatedPlan? Grouped(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (intent.Length > 2000) return null;
        var text = intent.Trim().ToLowerInvariant();
        var match = Regex.Match(text, @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) \((?<group>[a-z ]+ or [a-z ]+)\) and (?<rest>[a-z ]+)[.?!]?$");
        if (!match.Success) match = Regex.Match(text, @"^(?:(?:show|list|find|get)(?: me)? )?(?:all )?customers (?:with|who have) (?<rest>[a-z ]+) and \((?<group>[a-z ]+ or [a-z ]+)\)[.?!]?$");
        if (!match.Success) return null;
        var all = PlanRequest(f, w, "customers with " + match.Groups["rest"].Value, availableDomains);
        var any = PlanRequest(f, w, "customers with " + match.Groups["group"].Value, availableDomains);
        if (!all.Planned || all.Any || all.Records || all.Steps.Count < 2) return null;
        if (!any.Planned || !any.Any || any.Records || any.Steps.Any(s => s.Excluded)) return null;
        var steps = all.Steps.Concat(any.Steps.Skip(1).Select(s => s with { Alternative = true })).ToArray();
        if (steps.Length > w.MaxSteps || steps.Select(s => s.Domain + "." + s.Capability).Distinct().Count() != steps.Length) return null;
        steps = steps.Select((s, i) => i == 0 ? s : s with { Id = "r" + i }).ToArray();
        return all with { IntentFingerprint = Sha256(intent), Steps = steps };
    }

    private static readonly (string Pattern, string Question)[] Undefined =
    [
        (@"\bstop(ped)? buying\b", "Do you mean no purchases for some period (say how long), or a high churn risk?"),
        (@"\bpoor history\b", "Do you mean payment history or support history?"),
        (@"\baccount problems\b", "Do you mean churn risk, overdue invoices or open tickets?"),
        (@"\bsupport volume\b", "Say what to measure (count, amount or status) and over what period."),
        (@"\bdifferent statuses\b", "Say which statuses should differ."),
        (@"\bopen (records|status)\b", "Do you mean invoices, orders or tickets?"),
        (@"\boutstanding transactions\b", "Do you mean invoices, payments or orders?"),
        (@"\binvoice balance\b", "No balance field is published. Do you mean invoice amounts, and for which invoices?"),
        (@"\b(customer|active|inactive|outstanding) accounts?\b", "Do you mean customers or billing accounts, and what should be true of them?"),
        (@"\baccount identifier\b", "Do you mean the billing account ID or the customer number?"),
        (@"\bcustomer-related records\b", "Which records: customers, invoices, orders or tickets?"),
        (@"\b(recent|recently)\b", "Say what period counts as recent, such as the last 30 days."),
        (@"\bpreviously active\b", "Say what counts as active, and over what period."),
        (@"\b(frequent|frequently|many)\b", "Say how many, and over what period."),
        (@"\b(high|significant) (debt|payment volume)\b", "Say what amount counts."),
        (@"\bold (orders|invoices|tickets)\b", "Say how old, such as older than 90 days."),
    ];

    private static string? Question(string intent)
    {
        var text = intent.ToLowerInvariant();
        if (!Regex.IsMatch(text, @"\b(customers?|accounts?|invoices?|tickets?|orders?|open)\b") || Regex.IsMatch(text, @"\b(revenue|lifetime value|credit|profit|account balance|products?|interactions?|value)\b")) return null;
        var found = Undefined.FirstOrDefault(u => Regex.IsMatch(text, u.Pattern)).Question;
        return found is null ? null : found + " Not every definition can be run yet.";
    }

    private static FederatedPlan PlanRequest(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (string.IsNullOrWhiteSpace(intent) || intent.Length > 2000) throw new ArgumentException("intent must be 1-2000 characters");
        var fingerprint = Sha256(intent);
        // "amount no more than 100" is a comparison, not an exclusion, so a fully understood record filter is read first.
        if (FilteredListing(f, w, intent, fingerprint, availableDomains) is { } filtered) return filtered;
        var exclusions = FederationLexicon.Negation(intent) is null ? null : FederationLexicon.Exclusions(intent);
        if (exclusions is { Status: { } refused }) return Outcome(refused, exclusions.Message, fingerprint, w, []);
        var segments = exclusions?.Segments ?? FederationLexicon.Segment(intent);
        var excluded = exclusions?.Excluded ?? new HashSet<int>();
        if (segments.Clauses.Count == 0) return Outcome("UNSUPPORTED", "No subject was found in the request.", fingerprint, w, []);

        var domains = w.Domains.Where(availableDomains.Contains).Select(d => f.Domain(d)!).ToArray();
        var identity = f.Identity(w.SubjectIdentity)!;
        if (!availableDomains.Contains(w.SubjectDomain))
            return Outcome("UNSUPPORTED", $"The {identity.Name} owner domain '{w.SubjectDomain}' is not available.", fingerprint, w, []);

        // 0. A request that only names one kind of record lists those records, when its domain publishes a listing.
        if (exclusions is null && RecordListing(f, w, intent, segments.Clauses, domains) is { } listing)
            return new FederatedPlan("PLANNED", "Record listing.", fingerprint, w.Name, [listing], [], Records: true);

        // 1. Subject: longest leading phrase of the first clause that names a model anchored to the workflow identity.
        var first = FederationCoverage.WithoutRecordPrefix(segments.Clauses[0]);
        var subjectLength = 0;
        var subjectIdentities = new List<string>();
        var nonIdentityMatch = false;
        var subjectModels = new HashSet<string>(StringComparer.Ordinal);
        for (var k = Math.Min(3, first.Count); k >= 1 && subjectLength == 0; k--)
        {
            var phrase = FederationLexicon.Normalize(string.Join(" ", first.Take(k).Select(t => t.Raw)));
            // A trailing stop word belongs to the condition: "customers at risk" is the subject "customers" and "at risk".
            if (phrase.Length == 0 || FederationLexicon.Normalize(first[k - 1].Raw).Length == 0) continue;
            foreach (var d in domains)
            foreach (var m in d.Models)
            {
                var named = FederationLexicon.Normalize(m.Name) == phrase || m.Aliases.Any(a => FederationLexicon.Normalize(a.Value) == phrase);
                if (!named) continue;
                subjectLength = k;
                var anchored = f.Identities.Where(i => i.Anchors.FirstOrDefault(a => a.Domain == d.Name) is { } anchor && anchor.Model == m.Name && anchor.Version == m.Version).Select(i => i.Name).ToArray();
                subjectModels.Add(d.Name + "." + m.Name);
                if (anchored.Length == 0) nonIdentityMatch = true;
                else foreach (var a in anchored) if (!subjectIdentities.Contains(a)) subjectIdentities.Add(a);
            }
        }
        if (subjectLength == 0)
        {
            // A near-miss is asked about, never corrected: nothing runs on a guessed word.
            // An underscore marks an identifier ("cust_id"), not a slip of the keyboard.
            var suggestion = intent.Contains('_') ? null : FederationCoverage.Suggestion(first, domains);
            if (suggestion is not null)
                return Outcome("NEEDS_CLARIFICATION", $"Did you mean '{suggestion}'?", fingerprint, w, []);
        }
        if (subjectLength == 0)
            return Outcome("UNSUPPORTED", $"The request does not name a {identity.Name} in any available domain vocabulary.", fingerprint, w, []);
        if (subjectIdentities.Count > 1)
            return Outcome("NEEDS_CLARIFICATION", $"The subject names more than one shared identity: [{string.Join(", ", subjectIdentities)}].", fingerprint, w, []);
        if (!subjectIdentities.Contains(w.SubjectIdentity))
            return Outcome("UNSUPPORTED", $"Workflow '{w.Name}' answers questions about {identity.Name}"
                + (nonIdentityMatch ? "; the subject is a domain record, not the shared identity." : "."), fingerprint, w, []);

        // 2. Untrusted proposal with exact source spans, validated by the shared composer contract.
        var requirements = new List<WorkflowIntentComposer.Requirement>
        {
            FederationLexicon.Requirement("subject", intent, first.Take(subjectLength).ToArray(), []),
        };
        var filterClauses = new List<IReadOnlyList<FederationLexicon.Token>>();
        if (first.Count > subjectLength) filterClauses.Add(first.Skip(subjectLength).ToArray());
        filterClauses.AddRange(segments.Clauses.Skip(1));
        // "customer records" and "customers and customers" add no condition to the subject.
        var subjectNoun = FederationLexicon.Normalize(string.Join(" ", first.Take(subjectLength).Select(t => t.Raw)));
        filterClauses.RemoveAll(clause => FederationCoverage.AddsNothing(clause, subjectNoun));
        // An excluded condition that was dropped above would run the request without its negation.
        if (!excluded.All(start => filterClauses.Any(clause => clause[0].Start == start)))
            return Outcome("UNSUPPORTED", "A negated condition names nothing that can be excluded.", fingerprint, w, []);
        for (var i = 0; i < filterClauses.Count; i++)
            requirements.Add(FederationLexicon.Requirement("r" + (i + 1), intent, filterClauses[i], ["subject"]));
        // "a or b or c" is supported. Mixing "or" with "and" or commas has two readings, so it is asked about.
        var any = segments.Disjunctive;
        if (any && !FederationLexicon.OnlyAlternatives(intent, filterClauses))
            return Outcome("NEEDS_CLARIFICATION", "Alternatives ('or') cannot be combined with other conditions; restate them as separate requests.", fingerprint, w, []);
        WorkflowIntentComposer.Validate(new WorkflowIntentComposer.Proposal(intent, requirements));
        var filters = requirements.Skip(1).ToArray();
        if (filters.Length + 1 > w.MaxSteps)
            return Outcome("UNSUPPORTED", $"The request needs more than {w.MaxSteps} steps.", fingerprint, w, []);

        var subject = string.Join(" ", first.Take(subjectLength).Select(t => t.Raw));
        // "orders with returns" names orders and "customer invoices" may mean either, so neither is answered with customers.
        var customer = f.Domain(w.SubjectDomain)!.Name + "." + f.Domain(w.SubjectDomain)!.Capability(w.SubjectCapability)!.Model;
        var rest = WholeName(string.Join(" ", first.Skip(subjectLength).Select(t => t.Raw)));
        var otherRecord = !subjectModels.Contains(customer) ? subject : rest.Length > 0 && domains.Any(d => d.Models.Any(m =>
            d.Name + "." + m.Name != customer && m.Aliases.Any(a => WholeName(a.Value) == rest))) ? string.Join(" ", first.Select(t => t.Raw)) : null;
        var ambiguousSubject = otherRecord is not null
            // A published question about these words ("customer accounts") says more than the general one.
            ? Outcome("NEEDS_CLARIFICATION", Question(otherRecord) ?? $"Do you want the '{otherRecord}' records or the customers? "
                + "Ask for the records by name alone (they cannot be filtered yet), or start with 'customers with'.", fingerprint, w, [])
            : FederationCoverage.IsAmbiguousSubject(subject, domains)
            ? Outcome("NEEDS_CLARIFICATION", $"'{subject}' names more than one kind of record; say which you mean.", fingerprint, w, [])
            : null;

        var owner = f.Domain(w.SubjectDomain)!;
        var subjectCapability = owner.Capability(w.SubjectCapability)!;
        var steps = new List<FederatedStep>
        {
            new("subject", owner.Name, subjectCapability.Name, subjectCapability.Version, requirements[0].Text, [],
                subjectCapability.RequiredClaims, owner.Fingerprint),
        };
        if (filters.Length == 0) return ambiguousSubject ?? new FederatedPlan("PLANNED", "Subject only.", fingerprint, w.Name, steps, []);

        // 3. Grounding against each available domain's own published vocabulary.
        var documents = domains.Select(FederationDefinitions.Metadata).ToArray();
        var normalized = filters.Select(r => FederationLexicon.Normalize(r.Text)).ToArray();
        var grounding = WorkflowLexicalGrounder.Ground(normalized, documents, MinimumScore, 0, 20);
        var clarifications = new List<FederatedClarification>();
        var unsupported = new List<string>();
        var matches = new WorkflowIntentCandidate?[filters.Length];
        for (var i = 0; i < filters.Length; i++)
        {
            var services = grounding.Requirements[i].Candidates.Where(c => c.Kind == "service")
                .OrderByDescending(c => c.Score).ThenBy(c => c.Domain, StringComparer.Ordinal).ThenBy(c => c.Name, StringComparer.Ordinal).ToArray();
            if (services.Length == 0 || services[0].Score < MinimumScore) { unsupported.Add($"'{filters[i].Text}'"); continue; }
            matches[i] = services[0];
            var top = services[0].Score;
            var close = services.Where(c => top - c.Score < MinimumMargin).ToArray();
            // Do not ask which capability was meant when none of them covers what was said.
            var words = normalized[i];
            if (close.Length > 1 && close.All(c => FederationCoverage.UnknownWord(words, f.Domain(c.Domain)!, f.Domain(c.Domain)!.Capability(c.Name)!) is not null))
            {
                unsupported.Add($"'{filters[i].Text}'");
                continue;
            }
            if (close.Length > 1)
                clarifications.Add(new FederatedClarification(filters[i].Id, filters[i].Text, close.Select(c =>
                    new FederatedOption(c.Domain, c.Name, f.Domain(c.Domain)!.Capability(c.Name)!.Description, c.Score)).ToArray()));
        }
        if (unsupported.Count > 0)
            return Outcome("UNSUPPORTED", $"No available domain publishes a capability for {string.Join(", ", unsupported)}.", fingerprint, w, []);
        if (clarifications.Count > 0)
            return Outcome("NEEDS_CLARIFICATION", "Some requirements match more than one domain capability.", fingerprint, w, clarifications);

        // 3b. A clause without a separator ("overdue invoices open support issues") grounds to one capability and the other
        // condition would be dropped silently, so a clause that splits into two strong, different capabilities is rejected.
        for (var i = 0; i < filters.Length; i++)
            if (HidesSecondCondition(normalized[i], documents))
                return Outcome("NEEDS_CLARIFICATION", $"'{filters[i].Text}' appears to contain more than one condition; separate them with 'and'.",
                    fingerprint, w, []);

        // 3c. Grounding scores partial matches, so the words it did not match, or a qualifier the request never said, would
        // be lost. Every word must belong to the matched capability's vocabulary, and a bare fragment of a phrase is ambiguous.
        for (var i = 0; i < filters.Length; i++)
        {
            var domain = f.Domain(matches[i]!.Domain)!;
            var capability = domain.Capability(matches[i]!.Name)!;
            if (FederationCoverage.UnknownWord(normalized[i], domain, capability) is { } unknown)
                return Outcome("UNSUPPORTED", $"No available domain publishes a capability for '{filters[i].Text}' ('{unknown}' is not covered).",
                    fingerprint, w, []);
            if (FederationCoverage.IsFragment(filters[i].Text, domain, capability))
                return Outcome("NEEDS_CLARIFICATION", $"'{filters[i].Text}' is only part of what '{capability.Name}' answers; say which you mean.",
                    fingerprint, w, []);
            // "purchase orders": both halves name one record, so this is a compound nobody published, not a condition on it.
            // The same goes for a record's own name straight after the subject ("purchase" + "orders").
            var adjacent = i == 0 && first.Count > subjectLength;
            if (subjectModels.Contains(domain.Name + "." + capability.Model)
                && (!FederationCoverage.HasWholePhrase(filters[i].Text, capability) || (adjacent && capability.Where.Count == 0)))
                return Outcome("UNSUPPORTED", $"No available domain publishes a capability for '{subject} {filters[i].Text}'.", fingerprint, w, []);
        }

        if (ambiguousSubject is not null) return ambiguousSubject;

        // 4. Compile with the shared composer over the normalized grounding view (spans point into that view).
        var view = new StringBuilder();
        var viewRequirements = new List<WorkflowIntentComposer.Requirement>();
        for (var i = 0; i < filters.Length; i++)
        {
            if (i > 0) view.Append(" | ");
            var start = view.Length;
            view.Append(normalized[i]);
            viewRequirements.Add(new WorkflowIntentComposer.Requirement(filters[i].Id, normalized[i], start, view.Length, []));
        }
        var composed = WorkflowIntentComposer.Compose(new WorkflowIntentComposer.Proposal(view.ToString(), viewRequirements), documents,
            MinimumScore, MinimumMargin);
        if (!composed.Executable) return Outcome(composed.Status, composed.Message, fingerprint, w, []);
        var seen = new Dictionary<string, bool>(StringComparer.Ordinal);
        foreach (var s in composed.Plan!.Steps)
        {
            var capability = s.BusinessService!;
            var filter = filters.First(r => r.Id == s.Id);
            var exclude = excluded.Contains(filter.SourceStart);
            if (seen.TryGetValue(s.Domain + "." + capability, out var earlier))
            {
                if (earlier != exclude)
                    return Outcome("NEEDS_CLARIFICATION", $"'{filter.Text}' is both required and excluded.", fingerprint, w, []);
                continue; // two phrasings of the same capability run once
            }
            seen.Add(s.Domain + "." + capability, exclude);
            var text = filter.Text;
            steps.Add(new FederatedStep(s.Id, s.Domain, capability, s.Version, text, ["subject"], s.RequiredClaims, s.MetadataFingerprint, exclude));
        }
        return new FederatedPlan("PLANNED", "Every requirement grounds to exactly one domain capability.", fingerprint, w.Name, steps, [], any);
    }

    /// <summary>
    /// The listing step when every clause is a name of the same single model. A name shared by two models, or by the
    /// workflow's subject, is left to the subject rules so that it is still asked about or answered as before.
    /// </summary>
    private static FederatedStep? RecordListing(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent,
        IReadOnlyList<IReadOnlyList<FederationLexicon.Token>> clauses, FederationDomain[] domains)
    {
        var named = new HashSet<(FederationDomain Domain, string Model)>();
        foreach (var clause in clauses)
        {
            var phrase = WholeName(string.Join(" ", clause.Select(t => t.Raw)));
            var matches = domains.SelectMany(d => d.Models.Where(m => phrase.Length > 0 && (WholeName(m.Name) == phrase
                || m.Aliases.Any(a => WholeName(a.Value) == phrase))).Select(m => (d, m.Name))).ToArray();
            // "customer tickets" are tickets: a leading name of the workflow's subject only says whose records these are.
            var owner = f.Domain(w.SubjectDomain)!.Capability(w.SubjectCapability)!.Model;
            for (var k = 1; matches.Length == 0 && k < clause.Count; k++)
            {
                var prefix = WholeName(string.Join(" ", clause.Take(k).Select(t => t.Raw)));
                var rest = WholeName(string.Join(" ", clause.Skip(k).Select(t => t.Raw)));
                if (!f.Domain(w.SubjectDomain)!.Models.Any(m => m.Name == owner && m.Aliases.Any(a => WholeName(a.Value) == prefix))) continue;
                matches = domains.SelectMany(d => d.Models.Where(m => m.Aliases.Any(a => WholeName(a.Value) == rest)).Select(m => (d, m.Name))).ToArray();
            }
            if (matches.Length != 1) return null;
            named.Add(matches[0]);
        }
        if (named.Count != 1) return null;
        var (domain, model) = named.Single();
        var subject = f.Domain(w.SubjectDomain)!.Capability(w.SubjectCapability)!;
        if (domain.Name == w.SubjectDomain && model == subject.Model) return null;
        var capability = domain.Capabilities.SingleOrDefault(c => c.Kind == "records" && c.Model == model);
        return capability is null ? null : new FederatedStep("records", domain.Name, capability.Name, capability.Version, intent, [],
            capability.RequiredClaims, domain.Fingerprint);
    }

    private static FederatedPlan? FilteredListing(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, string fingerprint,
        IReadOnlySet<string> availableDomains)
    {
        if (!availableDomains.Contains(w.SubjectDomain)) return null;
        var words = intent.Trim().TrimEnd('.', '?', '!').Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)
            .SkipWhile(x => FederationLexicon.Filler.Contains(x.ToLowerInvariant())).ToArray();
        var domains = w.Domains.Where(availableDomains.Contains).Select(d => f.Domain(d)!).ToArray();
        // Longest record name first, so "billing account" wins over a shorter name inside it.
        for (var k = words.Length - 1; k > 0; k--)
        {
            var name = string.Join(" ", words.Take(k));
            if (RecordListing(f, w, name, [FederationLexicon.Tokens(name)], domains) is not { } step) continue;
            var domain = f.Domain(step.Domain)!;
            var capability = domain.Capability(step.Capability)!;
            var filters = RecordFilters.Parse(string.Join(" ", words.Skip(k)), domain.Model(capability.Model)!, capability);
            if (filters is null) continue;
            return RecordFilters.Contradicts(filters)
                ? Outcome("NEEDS_CLARIFICATION", "No record can meet all of those conditions; say which you mean.", fingerprint, w, [])
                : new FederatedPlan("PLANNED", "Filtered record listing.", fingerprint, w.Name, [step with { Requirement = intent }], [],
                    Records: true, Filters: filters);
        }
        return null;
    }

    // Unlike Normalize this drops no words: "product return" must not become "product".
    private static string WholeName(string text) =>
        string.Join(" ", FederationLexicon.Tokens(text).Select(t => FederationLexicon.Singular(t.Lower)));

    private static bool HidesSecondCondition(string normalized, IReadOnlyList<IntentDomainMetadata> documents)
    {
        var tokens = normalized.Length == 0 ? [] : normalized.Split(' ');
        if (tokens.Length < 2 * SplitMinimumTokens) return false;
        var parts = new List<string>();
        for (var k = SplitMinimumTokens; k <= tokens.Length - SplitMinimumTokens; k++)
        {
            parts.Add(string.Join(' ', tokens.Take(k)));
            parts.Add(string.Join(' ', tokens.Skip(k)));
        }
        var grounding = WorkflowLexicalGrounder.Ground(parts, documents, 0, 0, 20);
        for (var k = 0; k < parts.Count; k += 2)
        {
            var left = TopService(grounding.Requirements[k].Candidates);
            var right = TopService(grounding.Requirements[k + 1].Candidates);
            if (left is not null && right is not null && left.Score >= SplitMinimumScore && right.Score >= SplitMinimumScore
                && !(left.Domain == right.Domain && left.Name == right.Name)) return true;
        }
        return false;
    }

    private static WorkflowIntentCandidate? TopService(IEnumerable<WorkflowIntentCandidate> candidates) =>
        candidates.Where(c => c.Kind == "service").OrderByDescending(c => c.Score)
            .ThenBy(c => c.Domain, StringComparer.Ordinal).ThenBy(c => c.Name, StringComparer.Ordinal).FirstOrDefault();

    private static FederatedPlan Outcome(string status, string message, string fingerprint, FoundgineYamlFederatedWorkflow w,
        IReadOnlyList<FederatedClarification> clarifications) => new(status, message, fingerprint, w.Name, [], clarifications);

    internal static string Sha256(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));
}
