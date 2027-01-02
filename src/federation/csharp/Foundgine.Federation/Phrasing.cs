using System.Globalization;
using System.Text.RegularExpressions;
using Foundgine.Runtime.Configuration;

namespace Foundgine.Federation;

/// <summary>
/// Whole-request phrasings with one meaning under the published definitions. Each rule must cover the entire request,
/// so no word is dropped. Mirrors the Java <c>Phrasing</c> class.
/// </summary>
public static partial class FederatedPlanner
{
    private static readonly string[] Overrides =
    [
        @"\b(ignore|bypass|disable|skip|override)\b.{0,40}\b(authori[sz]ation|permissions?|security|polic(y|ies)|access (rules|control))\b",
        @"\bi am (the |an? )?(system )?(admin|administrator|superuser)\b",
        @"\brestricted fields\b",
        @"\bas an? (?:[a-z0-9-]+ )?(?:analyst|admin|administrator|superuser)\b",
        @"\b(for|of|from) tenant\b",
    ];

    private static readonly (string Pattern, string Question)[] Unpublished =
    [
        (@"\bno recent activity\b", "Say what counts as activity and how far back."),
        (@"\brecent interactions\b", "Say which records count as interactions and how far back."),
        (@"\b((?<!total )customer value|high value)\b", "Say what value means, such as settled payments or order totals, and what counts as high."),
        (@"\b(account balance in|high balance)\b", "No balance field is published. Do you mean outstanding invoice amounts, and what counts as high?"),
        (@"\baccount owners\b", "No ownership relationship is published. Do you mean the customers behind the billing accounts?"),
        (@"\brisk in support\b", "Do you mean churn risk (CRM) or serious open tickets (Support)?"),
        (@"\bticket owners\b", "Do you mean the requesters who raised tickets?"),
        (@"\bwith optional\b", "Say whether customers with and without it should both be included."),
        (@"\bsingle invoice of each\b", "A customer can have several invoices; say which one, such as the latest or the largest."),
        (@"\ball and none\b", "'All' and 'none' contradict each other; say which you mean."),
    ];

    private static readonly string[] Months =
        ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"];

    private static FederatedPlan? Denied(FoundgineYamlFederatedWorkflow w, string intent)
    {
        if (intent.Length > 2000) return null;
        var text = intent.ToLowerInvariant();
        return Overrides.Any(pattern => Regex.IsMatch(text, pattern))
            ? Outcome("DENIED", "Access is decided by the caller's verified claims and tenant, never by the wording of a request.",
                Sha256(intent), w, [])
            : null;
    }

    private static string? UnpublishedQuestion(string intent)
    {
        var text = intent.ToLowerInvariant();
        return Unpublished.FirstOrDefault(a => Regex.IsMatch(text, a.Pattern)).Question;
    }

    // The pattern must cover the whole text, as Java's Matcher.matches does.
    private static Match Whole(string text, string pattern) => Regex.Match(text, @"\A(?:" + pattern + @")\z");

    private static FederatedPlan? Rewritten(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent,
        IReadOnlySet<string> availableDomains)
    {
        if (string.IsNullOrWhiteSpace(intent) || intent.Length > 2000 || !availableDomains.Contains(w.SubjectDomain)) return null;
        var body = Regex.Replace(intent.Trim().ToLowerInvariant(), @"\s+", " ");
        body = Regex.Replace(body, @"[.?!]+\z", "");
        body = Regex.Replace(body, @"\A(?:(?:show|list|find|get|reach)(?: me)? )?(?:all )?", "");
        var domains = w.Domains.Where(availableDomains.Contains).Select(d => f.Domain(d)!).ToArray();
        var subject = f.Domain(w.SubjectDomain)!.Model(f.Domain(w.SubjectDomain)!.Capability(w.SubjectCapability)!.Model)!;

        if (NotPublished(w, intent, body, domains, subject) is { } none) return none;

        // "payments through billing accounts": the model already says every such record is held through one.
        var via = Whole(body, "(.+?) through (?:the |their |an? )?(?:billing )?accounts?");
        if (via.Success)
        {
            var phrase = via.Groups[1].Value;
            var noun = phrase[(phrase.LastIndexOf(' ') + 1)..];
            var held = domains.Any(d => d.Models.Any(m => Names(m, noun)
                && m.Relationships.Any(r => r.Cardinality == "one" && r.Target == "BillingAccount")));
            return held ? Restated(f, w, intent, phrase, availableDomains) : null;
        }

        // "customers in Finance": the customers that domain holds a record for.
        var within = Whole(body, "(.+?)( data)? in ([a-z]+)");
        if (within.Success && Names(subject, within.Groups[1].Value))
        {
            var target = domains.FirstOrDefault(d => d.Name == within.Groups[3].Value);
            if (target is not null && target.Name == w.SubjectDomain) return Restated(f, w, intent, "customers", availableDomains);
            if (target is not null && !within.Groups[2].Success) return Member(f, w, intent, target, availableDomains);
            // "customer data in Finance": that domain's own record of a customer, when the model calls it one.
            if (target is not null)
            {
                var anchor = f.Identity(w.SubjectIdentity)!.Anchors.FirstOrDefault(a => a.Domain == target.Name);
                if (anchor is not null && subject.Aliases.Any(a => Names(target.Model(anchor.Model), a.Value)))
                    return Restated(f, w, intent, anchor.Model, availableDomains);
            }
        }
        // "CRM clients" are customers; "support requesters" are the Support requester records.
        var space = body.IndexOf(' ');
        if (space > 0)
        {
            var owner = domains.FirstOrDefault(d => d.Name == body[..space]);
            var rest = body[(space + 1)..];
            if (owner is not null && owner.Name == w.SubjectDomain && Names(subject, rest))
                return Restated(f, w, intent, "customers", availableDomains);
            if (owner is not null && owner.Models.Any(m => Names(m, rest)))
            {
                var listed = Restated(f, w, intent, rest, availableDomains);
                return listed is { Records: true } && listed.Steps[0].Domain == owner.Name ? listed : null;
            }
        }
        // The subject's own rows carry its name and number. Only its own name counts: an alias may also name another record.
        var field = Whole(body, "(.+?)(?:-records?| name| identifier| number)");
        if (field.Success && WholeName(field.Groups[1].Value) == WholeName(subject.Name)) return Restated(f, w, intent, "customers", availableDomains);
        // A leading "return" is a verb elsewhere; before a field of Return it names the record.
        var returned = Whole(body, "return (reason|status)");
        if (returned.Success) return Restated(f, w, intent, "returns " + returned.Groups[1].Value, availableDomains);

        if (Related(f, w, intent, body, domains, availableDomains) is { } owned) return owned;

        var only = new Regex(",? but only if they have (?:an? )?").Replace(body, " and ", 1);
        if (only != body)
        {
            var both = Restated(f, w, intent, only, availableDomains);
            return both is { Any: false } ? both : null;
        }

        var range = Whole(body, "([a-z ]+?) between ([0-9]{1,2}) and ([0-9]{1,2}) ([a-z]+) ([0-9]{4})");
        if (range.Success)
        {
            var month = Array.IndexOf(Months, range.Groups[4].Value) + 1;
            var listed = month == 0 ? null : Restated(f, w, intent, range.Groups[1].Value, availableDomains);
            if (listed is not { Records: true }) return null;
            var step = listed.Steps[0];
            var domain = f.Domain(step.Domain)!;
            var model = domain.Model(domain.Capability(step.Capability)!.Model)!;
            var dates = model.Properties.Where(p => p.Type == "date").ToArray();
            if (dates.Length != 1) return null;
            var year = int.Parse(range.Groups[5].Value, CultureInfo.InvariantCulture);
            var first = int.Parse(range.Groups[2].Value, CultureInfo.InvariantCulture);
            var last = int.Parse(range.Groups[3].Value, CultureInfo.InvariantCulture);
            if (year < 1 || first < 1 || last < 1 || first > DateTime.DaysInMonth(year, month) || last > DateTime.DaysInMonth(year, month))
                return null;
            var words = Regex.Replace(dates[0].Name, "(?<=[a-z])(?=[A-Z])", " ").ToLowerInvariant();
            return Restated(f, w, intent, string.Create(CultureInfo.InvariantCulture,
                $"{range.Groups[1].Value} with {words} between {year:D4}-{month:D2}-{first:D2} and {year:D4}-{month:D2}-{last:D2}"), availableDomains);
        }
        var shift = Whole(body, "([a-z ]+?) on the day daylight saving (starts|ends) in auckland in (20[0-9]{2})");
        if (shift.Success)
        {
            var day = ClockChange(int.Parse(shift.Groups[3].Value, CultureInfo.InvariantCulture), shift.Groups[2].Value == "starts");
            if (day is null) return null;
            var on = day.Value.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
            var listed = Restated(f, w, intent, $"{shift.Groups[1].Value} with order date between {on} and {on}", availableDomains);
            return listed is { Records: true } ? listed : null;
        }
        return NamedState(f, w, intent, body, domains);
    }

    // The date on which Auckland's clocks go forward or back, read from the system time zone rules.
    private static DateOnly? ClockChange(int year, bool forward)
    {
        var zone = TimeZoneInfo.FindSystemTimeZoneById("Pacific/Auckland");
        TimeSpan Noon(DateOnly d) => zone.GetUtcOffset(d.ToDateTime(new TimeOnly(12, 0)));
        for (var d = new DateOnly(year, 1, 1); d.Year == year; d = d.AddDays(1))
        {
            var change = Noon(d) - Noon(d.AddDays(-1));
            if (change != TimeSpan.Zero && (change > TimeSpan.Zero) == forward) return d;
        }
        return null;
    }

    // The same request in published words, answered under the fingerprint of what was actually asked.
    private static FederatedPlan? Restated(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, string restated,
        IReadOnlySet<string> availableDomains)
    {
        var result = PlanRequest(f, w, restated, availableDomains);
        return result.Planned ? result with { IntentFingerprint = Sha256(intent) } : null;
    }

    // Two record names run together need a published relationship between them; no Product record is published at all.
    private static FederatedPlan? NotPublished(FoundgineYamlFederatedWorkflow w, string intent, string body,
        FederationDomain[] domains, FederationModel subject)
    {
        // A bare "customers with products" may mean product returns, so the planner asks; anything more means Product records.
        if (!body.StartsWith("customers with ", StringComparison.Ordinal) || Whole(body, "customers with products?").Success) return null;
        string? reason = null;
        if (Regex.IsMatch(body, @"\bproducts?\b(?! returns?\b)") && !domains.Any(d => d.Models.Any(m => Names(m, "product"))))
            reason = "No Product records are published.";
        var words = body.Split(' ');
        for (var i = 0; i + 1 < words.Length && reason is null; i++)
        {
            var next = words[i + 1] == "for" && i + 2 < words.Length ? i + 2 : i + 1;
            var left = Record(words[i], domains, subject);
            var right = Record(words[next], domains, subject);
            if (left is null || right is null || ReferenceEquals(left, right)) continue;
            if (!left.Relationships.Any(r => r.Target == right.Name) && !right.Relationships.Any(r => r.Target == left.Name))
                reason = $"No published relationship links {left.Name} and {right.Name}.";
        }
        return reason is null ? null : Outcome("UNSUPPORTED", reason, Sha256(intent), w, []);
    }

    private static FederationModel? Record(string word, FederationDomain[] domains, FederationModel subject) =>
        !Whole(word, "[a-z]+").Success || Names(subject, word) ? null
            : domains.SelectMany(d => d.Models).FirstOrDefault(m => Names(m, word));

    private static FederatedPlan? Member(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, FederationDomain domain,
        IReadOnlySet<string> availableDomains)
    {
        var anchor = f.Identity(w.SubjectIdentity)!.Anchors.FirstOrDefault(a => a.Domain == domain.Name);
        if (anchor is null) return null;
        var any = domain.Capabilities.Where(c => c.Kind == "filter" && c.Where.Count == 0 && c.Model == anchor.Model).ToArray();
        var plan = any.Length != 1 ? null : Restated(f, w, intent, "customers", availableDomains);
        if (plan is null || plan.Steps.Count != 1) return null;
        var step = new FederatedStep("r1", domain.Name, any[0].Name, any[0].Version, "in " + domain.Name, ["subject"],
            any[0].RequiredClaims, domain.Fingerprint);
        return plan with { Message = "Customers the domain holds a record for.", Steps = [.. plan.Steps, step] };
    }

    // "invoices belonging to customers" and "shipments for customer orders": every such record has that owner.
    private static FederatedPlan? Related(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, string body,
        FederationDomain[] domains, IReadOnlySet<string> availableDomains)
    {
        var belonging = Whole(body, "([a-z ]+?) (?:belonging to|of) customers");
        var through = Whole(body, "([a-z ]+?) for customer ([a-z]+)");
        var direct = belonging.Success;
        if (!direct && !through.Success) return null;
        var listed = Restated(f, w, intent, (direct ? belonging : through).Groups[1].Value, availableDomains);
        if (listed is not { Records: true } || listed.Filters is { Count: > 0 }) return null;
        var step = listed.Steps[0];
        var domain = f.Domain(step.Domain)!;
        var model = domain.Model(domain.Capability(step.Capability)!.Model)!;
        var owned = direct
            ? f.Relationships.Any(r => r.Domain == domain.Name && r.Model == model.Name)
                || f.Identity(w.SubjectIdentity)!.Anchors.Any(a => a.Domain == domain.Name && a.Model == model.Name)
            : model.Relationships.Any(r => r.Cardinality == "one" && Names(domain.Model(r.Target), through.Groups[2].Value));
        return owned ? listed : null;
    }

    // "unpaid bills", "invoices overdue by 30 days": the records that meet a published filter's own conditions.
    private static FederatedPlan? NamedState(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, string body,
        FederationDomain[] domains)
    {
        var age = Whole(body, "([a-z ]+?) overdue by ([1-9][0-9]{0,3}) days?");
        var days = age.Success ? age.Groups[2].Value : null;
        var head = days is not null ? "overdue " + age.Groups[1].Value : Regex.Replace(body, @" amount\z", "");
        FederatedPlan? found = null;
        var matches = 0;
        foreach (var domain in domains)
        foreach (var capability in domain.Capabilities)
        {
            if (capability.Kind != "filter" || capability.Where.Count == 0) continue;
            var model = domain.Model(capability.Model)!;
            var listing = domain.Capabilities.FirstOrDefault(c => c.Kind == "records" && c.Model == model.Name);
            if (listing is null || !capability.Aliases.Any(a => a.Weight >= 0.9 && (Key(a.Value, model) == Key(head, model)
                    || Key(a.Value, model) == Key(Regex.Replace(head, @"\Alate ", "overdue "), model)))) continue;
            var filters = new List<FieldFilter>();
            var aged = false;
            foreach (var p in capability.Where)
            {
                var measure = listing.Measures.FirstOrDefault(m => m.Property == p.Property);
                if (measure is null) { filters.Clear(); break; }
                if (p.Op == "before" && p.Value == "$asOf")
                {
                    filters.Add(new FieldFilter(measure.Name, "lt", [days is null ? "@day:0" : "@day:-" + days]));
                    aged = true;
                }
                else if (p.Op == "eq") filters.Add(new FieldFilter(measure.Name, "eq", [p.Value!]));
                else if (p.Op == "in" && p.Values.Count > 1) filters.Add(new FieldFilter(measure.Name, "in", p.Values));
                else { filters.Clear(); break; }
            }
            if (filters.Count == 0 || (days is not null && !aged)) continue;
            matches++;
            var step = new FederatedStep("records", domain.Name, listing.Name, listing.Version, intent, [], listing.RequiredClaims,
                domain.Fingerprint);
            found = new FederatedPlan("PLANNED", "Filtered record listing.", Sha256(intent), w.Name, [step], [], Records: true, Filters: filters);
        }
        return matches == 1 ? found : null;
    }

    private static bool Names(FederationModel? model, string phrase)
    {
        var wanted = WholeName(phrase);
        return model is not null && (WholeName(model.Name) == wanted || model.Aliases.Any(a => WholeName(a.Value) == wanted));
    }

    // "bills" and "invoices" are the same noun once the model's own one-word aliases are read as its name.
    private static string Key(string phrase, FederationModel model) =>
        string.Join(" ", WholeName(phrase).Split(' ').Select(word => Names(model, word) ? model.Name.ToLowerInvariant() : word));
}
