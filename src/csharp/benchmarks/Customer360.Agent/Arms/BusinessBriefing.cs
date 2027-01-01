using System.Text;
using Foundgine.Federation;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>
/// The business knowledge given to every model-backed arm. It is generated from the same definitions the Foundgine arm reads
/// (domains, models, aliases, capability filters, shared identity), so no arm knows business words or rules that another does not.
/// It contains no scenario, expected answer, data row, caller token or claim. Do not hand-edit per question.
/// </summary>
public static class BusinessBriefing
{
    public static string Build(FederationDefinition federation, string asOf)
    {
        var text = new StringBuilder();
        text.AppendLine().AppendLine("## Business briefing");
        text.AppendLine($"Data date (\"today\" for anything overdue or past due): {asOf}.");

        text.AppendLine().AppendLine("### How to read a question");
        text.AppendLine("- Questions are about customers. Each domain names the customer in its own way; all of them share one customer number.");
        text.AppendLine("- A question about a kind of record or subject that no domain below describes is unsupported.");
        text.AppendLine("- Several conditions joined by \"and\" mean customers that satisfy all of them.");
        text.AppendLine("- A phrase that names more than one capability equally well is ambiguous: ask which one is meant.");
        text.AppendLine("- A condition that no capability covers is unsupported. Do not substitute a nearby one.");

        text.AppendLine().AppendLine("### Shared customer identity");
        foreach (var identity in federation.Identities)
            text.AppendLine($"- {identity.Name} (owned by {identity.Owner}): " +
                string.Join(", ", identity.Anchors.Select(a => $"{a.Domain}.{a.Model}.{a.Property}")));

        foreach (var domain in federation.Domains.Where(d => d.Capabilities.Count > 0))
        {
            text.AppendLine().AppendLine($"### Domain {domain.Name}: {domain.Description}");
            foreach (var model in domain.Models)
                text.AppendLine($"- Record {model.Name}: {model.Description} " +
                    (model.Aliases.Count > 0 ? $"Also called: {string.Join(", ", model.Aliases.Select(a => a.Value))}. " : "") +
                    $"Fields: {string.Join(", ", model.Properties.Select(p => p.Name))}.");
            foreach (var capability in domain.Capabilities.Where(c => c.Kind != "records"))
            {
                text.Append($"- Tool {domain.Name}_{capability.Name}: {capability.Description}");
                if (capability.Where.Count > 0)
                    text.Append($" Includes only {capability.Model} records where {string.Join(" and ", capability.Where.Select(Describe))}.");
                if (capability.Aliases.Count > 0)
                    text.Append(" Business phrases (match strength 0-1): " + string.Join(", ", capability.Aliases.Select(a =>
                        $"\"{a.Value}\" {a.Weight.ToString("0.##", System.Globalization.CultureInfo.InvariantCulture)}")) + ".");
                text.AppendLine();
            }
        }

        return text.ToString();
    }

    private static string Describe(FederationPredicate p) => p.Op switch
    {
        "eq" => $"{p.Property} is {p.Value}",
        "ne" => $"{p.Property} is not {p.Value}",
        "in" => $"{p.Property} is one of {string.Join("/", p.Values)}",
        "before" => $"{p.Property} is before {Date(p.Value)}",
        "after" => $"{p.Property} is after {Date(p.Value)}",
        _ => throw new InvalidOperationException($"Unsupported predicate operator '{p.Op}'."),
    };

    // "$asOf"-style placeholders refer to the data date stated at the top of the briefing.
    private static string Date(string? value) => value is null || value.Contains("asOf", StringComparison.OrdinalIgnoreCase) ? "the data date" : value;
}
