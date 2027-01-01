using System.Globalization;
using System.Text.RegularExpressions;

namespace Foundgine.Federation;

/// <summary>A condition on one published field of a record listing. "@day:-7"-style values are dates relative to asOf.</summary>
public sealed record FieldFilter(string Field, string Op, IReadOnlyList<string> Values);

/// <summary>
/// "invoices with amount over 100", "orders created last month". The grammar covers the whole request or matches nothing,
/// so no word is ever ignored. Mirrors the Java <c>RecordFilters</c> class.
/// </summary>
public static class RecordFilters
{
    private const string Value = @"\$?(?<v>[0-9]+(?:\.[0-9]+)?|[0-9]{4}-[0-9]{2}-[0-9]{2})";
    private static readonly (string Op, string Words)[] Comparisons =
    [
        ("gte", "at least|no less than"), ("lte", "at most|no more than"), ("ne", "not equal to|not"),
        ("gt", "greater than|more than|above|over"), ("lt", "less than|below|under"), ("eq", "exactly|equal to|equals"),
    ];

    /// <summary>The conditions in <paramref name="tail"/> (what follows the record name), or null when it is not fully understood.</summary>
    public static IReadOnlyList<FieldFilter>? Parse(string tail, FederationModel model, FederationCapability listing)
    {
        tail = tail.ToLowerInvariant();
        foreach (var measure in listing.Measures)
        {
            var property = model.Property(measure.Property!)!;
            var field = "(?:" + Regex.Escape(Words(property.Name)) + ")";
            var lead = "^(?:(?:with|whose|where) )?(?:the |an? )?" + field + " (?:is )?";
            var ordered = property.Type is "decimal" or "date";
            if (ordered)
            {
                var range = Regex.Match(tail, lead + "(?<kind>between|outside) " + Value.Replace("<v>", "<a>") + " (?:and|to) " + Value.Replace("<v>", "<b>") + "$");
                if (range.Success)
                {
                    var (kind, a, b) = (range.Groups["kind"].Value, range.Groups["a"].Value, range.Groups["b"].Value);
                    // "outside 500 to 100" would match everything, so reversed bounds are not read as "outside".
                    return Fits(property.Type, a) && Fits(property.Type, b) && !(kind == "outside" && Reversed(property.Type, a, b))
                        ? [new(measure.Name, kind, [a, b])] : null;
                }
                var parts = tail.Split(" and ");
                var found = new List<FieldFilter>();
                for (var i = 0; i < parts.Length; i++)
                {
                    var head = i == 0 ? lead : "^";
                    var match = Comparisons.Select(c => (c.Op, Match: Regex.Match(parts[i], head + "(?:" + c.Words + ") " + Value + "$")))
                        .FirstOrDefault(c => c.Match.Success);
                    if (match.Match is null || !Fits(property.Type, match.Match.Groups["v"].Value)) { found.Clear(); break; }
                    found.Add(new(measure.Name, match.Op, [match.Match.Groups["v"].Value]));
                }
                if (found.Count > 0) return found;
            }
            else
            {
                // "open or pending" is any of the values; "not open or pending" is none of them.
                var any = Regex.Match(tail, "^(?:with|whose|where) (?:the )?" + field + " (?:is )?(?<not>not )?(?<v>[a-z_]+(?: or [a-z_]+)+)$");
                if (any.Success)
                {
                    var values = any.Groups["v"].Value.Split(" or ");
                    return values.Any(v => v is "not" or "or" or "and") ? null
                        : [new(measure.Name, any.Groups["not"].Success ? "nin" : "in", values)];
                }
                // A value is one word; "open and closed" asks for both at once, which Contradicts reports.
                var text = Regex.Match(tail, "^(?:with|whose|where) (?:the )?" + field + " is (?<not>not )?(?<v>[a-z_]+)(?: and (?<w>[a-z_]+))?$");
                if (text.Success)
                {
                    // "not open and closed" has two readings, and "not" as a value is a slip.
                    if ((text.Groups["not"].Success && text.Groups["w"].Success) || text.Groups["v"].Value == "not" || text.Groups["w"].Value == "not")
                        return null;
                    var op = text.Groups["not"].Success ? "ne" : "eq";
                    var found = new List<FieldFilter> { new(measure.Name, op, [text.Groups["v"].Value]) };
                    if (text.Groups["w"].Success) found.Add(new(measure.Name, op, [text.Groups["w"].Value]));
                    return found;
                }
            }
        }
        return Dates(tail, model, listing) ?? Select(tail, model, listing);
    }

    /// <summary>"invoice amount": every record, showing only its ID and that field. "date" means the only date field.</summary>
    private static IReadOnlyList<FieldFilter>? Select(string tail, FederationModel model, FederationCapability listing)
    {
        var named = listing.Measures.Where(m => Words(model.Property(m.Property!)!.Name) == tail).ToArray();
        if (named.Length == 0 && tail == "date") named = listing.Measures.Where(m => model.Property(m.Property!)!.Type == "date").ToArray();
        return named.Length == 1 ? [new(named[0].Name, "select", [])] : null;
    }

    private static IReadOnlyList<FieldFilter>? Dates(string tail, FederationModel model, FederationCapability listing)
    {
        var dates = listing.Measures.Where(m => model.Property(m.Property!)!.Type == "date").ToArray();
        if (dates.Length != 1) return null;
        var field = dates[0];
        // "due" only means DueDate, "paid" only PaidDate, and the other verbs only an order date.
        var verbs = field.Property switch { "DueDate" => "due", "PaidDate" => "paid", "OrderDate" => "created|placed|purchased|ordered", _ => null };
        if (verbs is null) return null;
        var head = field.Property == "DueDate" ? "^due " : "^(?:(?:" + verbs + ") )?";
        FieldFilter[] Between(string from, string to) => [new(field.Name, "between", [from, to])];

        var bound = Regex.Match(tail, head + "(?<op>before|after) (?<v>[0-9]{4}-[0-9]{2}-[0-9]{2})$");
        if (bound.Success) return Fits("date", bound.Groups["v"].Value)
            ? [new(field.Name, bound.Groups["op"].Value == "before" ? "lt" : "gt", [bound.Groups["v"].Value])] : null;
        var rolling = Regex.Match(tail, head + "(?<way>in the last|within|in the next) (?<n>[1-9][0-9]{0,2}) (?<unit>day|month)s?$");
        if (rolling.Success)
        {
            var offset = "@" + rolling.Groups["unit"].Value + ":";
            var forward = rolling.Groups["way"].Value == "in the next" || (rolling.Groups["way"].Value == "within" && field.Property == "DueDate");
            return forward ? Between("@day:0", offset + rolling.Groups["n"].Value) : Between(offset + "-" + rolling.Groups["n"].Value, "@day:0");
        }
        var calendar = Regex.Match(tail, head + "(?<which>last|this|next) (?<unit>week|month|year)$");
        if (!calendar.Success) return null;
        var shift = calendar.Groups["which"].Value switch { "last" => "-1", "next" => "1", _ => "0" };
        var unit = calendar.Groups["unit"].Value;
        return Between($"@{unit}Start:{shift}", $"@{unit}End:{shift}");
    }

    private static string Words(string property) => Regex.Replace(property, "(?<=[a-z])(?=[A-Z])", " ").ToLowerInvariant();

    private static bool Fits(string type, string value) => type == "date"
        ? DateOnly.TryParseExact(value, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out _)
        : decimal.TryParse(value, NumberStyles.Number, CultureInfo.InvariantCulture, out _);

    private static bool Reversed(string type, string a, string b) => type == "date"
        ? string.CompareOrdinal(a, b) > 0
        : decimal.Parse(a, CultureInfo.InvariantCulture) > decimal.Parse(b, CultureInfo.InvariantCulture);

    /// <summary>True when no record could satisfy every condition, which is more likely a slip than a question.</summary>
    public static bool Contradicts(IReadOnlyList<FieldFilter> filters)
    {
        foreach (var field in filters.GroupBy(f => f.Field))
        {
            if (field.Where(f => f.Op == "eq").Select(f => f.Values[0]).Distinct().Count() > 1) return true;
            decimal? Number(FieldFilter f, int i) => decimal.TryParse(f.Values[i], CultureInfo.InvariantCulture, out var n) ? n : null;
            var low = field.Where(f => f.Op is "eq" or "gt" or "gte" or "between").Select(f => Number(f, 0)).Max();
            var high = field.Where(f => f.Op is "eq" or "lt" or "lte" or "between").Select(f => Number(f, f.Op == "between" ? 1 : 0)).Min();
            if (low is null || high is null) continue; // null == null, and dates have no numeric bounds
            if (low > high || (low == high && field.Any(f => f.Op is "gt" or "lt"))) return true;
        }
        return false;
    }

    private static DateOnly Resolve(string value, DateOnly asOf)
    {
        if (!value.StartsWith('@')) return DateOnly.ParseExact(value, "yyyy-MM-dd", CultureInfo.InvariantCulture);
        var parts = value[1..].Split(':');
        var n = int.Parse(parts[1], CultureInfo.InvariantCulture);
        var monday = asOf.AddDays(-(((int)asOf.DayOfWeek + 6) % 7));
        var month = new DateOnly(asOf.Year, asOf.Month, 1);
        return parts[0] switch
        {
            "day" => asOf.AddDays(n),
            "month" => asOf.AddMonths(n),
            "weekStart" => monday.AddDays(7 * n),
            "weekEnd" => monday.AddDays(7 * n + 6),
            "monthStart" => month.AddMonths(n),
            "monthEnd" => month.AddMonths(n + 1).AddDays(-1),
            "yearStart" => new DateOnly(asOf.Year + n, 1, 1),
            "yearEnd" => new DateOnly(asOf.Year + n, 12, 31),
            _ => throw new ArgumentException("unknown relative date " + value),
        };
    }

    /// <summary>Rejects a filter from a remote caller that is malformed, before any row is read.</summary>
    internal static void Validate(FieldFilter f, string type, string asOf)
    {
        var count = f.Op switch { "select" => 0, "between" or "outside" => 2, "eq" or "ne" or "gt" or "gte" or "lt" or "lte" => 1, _ => -1 };
        var ordered = type is "decimal" or "date";
        var list = f.Op is "in" or "nin"; // two or more text values
        if (f.Values is null || (list ? ordered || f.Values.Count < 2 : count < 0 || f.Values.Count != count || (!ordered && f.Op is not ("eq" or "ne" or "select"))))
            throw new ArgumentException($"invalid filter on '{f.Field}'");
        foreach (var value in f.Values)
        {
            if (value is null) throw new ArgumentException($"invalid filter on '{f.Field}'");
            try
            {
                if (type == "date") Resolve(value, DateOnly.ParseExact(asOf, "yyyy-MM-dd", CultureInfo.InvariantCulture));
                else if (type == "decimal") decimal.Parse(value, CultureInfo.InvariantCulture);
            }
            catch (Exception e) when (e is FormatException or OverflowException or IndexOutOfRangeException or ArgumentOutOfRangeException)
            {
                throw new ArgumentException($"invalid filter value on '{f.Field}'");
            }
        }
    }

    /// <summary>A missing value matches nothing, "ne" and "outside" included.</summary>
    internal static bool Matches(FieldFilter f, string type, string? actual, string asOf)
    {
        if (f.Op == "select") return true;
        if (actual is null) return false;
        int Compare(int i) => type switch
        {
            "decimal" => decimal.Parse(actual, CultureInfo.InvariantCulture).CompareTo(decimal.Parse(f.Values[i], CultureInfo.InvariantCulture)),
            "date" => DateOnly.ParseExact(actual, "yyyy-MM-dd", CultureInfo.InvariantCulture)
                .CompareTo(Resolve(f.Values[i], DateOnly.ParseExact(asOf, "yyyy-MM-dd", CultureInfo.InvariantCulture))),
            _ => string.Compare(actual, f.Values[i], StringComparison.OrdinalIgnoreCase),
        };
        var listed = f.Op is "in" or "nin" && f.Values.Any(v => string.Equals(actual, v, StringComparison.OrdinalIgnoreCase));
        return f.Op switch
        {
            "in" => listed, "nin" => !listed,
            "eq" => Compare(0) == 0, "ne" => Compare(0) != 0, "gt" => Compare(0) > 0, "gte" => Compare(0) >= 0,
            "lt" => Compare(0) < 0, "lte" => Compare(0) <= 0, "between" => Compare(0) >= 0 && Compare(1) <= 0,
            "outside" => Compare(0) < 0 || Compare(1) > 0, _ => throw new ArgumentException("unknown filter op " + f.Op),
        };
    }
}
