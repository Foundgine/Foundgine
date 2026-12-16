
using System.Text.Json;
using YamlDotNet.Serialization;
using YamlDotNet.Serialization.NamingConventions;

namespace Foundgine.Benchmarks.Customer360.Lexical;

public sealed class PermutationSuite
{
    public int Version { get; init; }
    public string Name { get; init; } = "";
    public PermutationLimits Limits { get; init; } = new();
    public List<PermutationGroup> PermutationGroups { get; init; } = [];

    public static PermutationSuite Load(string path)
    {
        if (!File.Exists(path))
        {
            throw new FileNotFoundException(
                $"Permutation suite not found: {path}", path);
        }

        return new DeserializerBuilder()
            .WithNamingConvention(UnderscoredNamingConvention.Instance)
            .Build()
            .Deserialize<PermutationSuite>(File.ReadAllText(path))
            ?? throw new InvalidDataException(
                $"Permutation suite is empty: {path}");
    }
}

public sealed class PermutationLimits
{
    public int MaxPermutationsPerTemplate { get; init; } = 256;
    public int MaxTotalCases { get; init; } = 2000;
    public int MaxAliasSlots { get; init; } = 8;
    public bool DeterministicOrder { get; init; } = true;
}

public sealed class PermutationGroup
{
    public string Id { get; init; } = "";
    public string ExpectedSignature { get; init; } = "";
    public string Template { get; init; } = "";

    public Dictionary<string, List<string>> Slots { get; init; } =
        new(StringComparer.Ordinal);

    public int MaxCases { get; init; } = 256;
}

public sealed record PermutationCase(
    string GroupId,
    string ExpectedSignature,
    string Prompt,
    int Ordinal);

public static class PermutationGenerator
{
    public static IReadOnlyList<PermutationCase> Generate(
        PermutationSuite suite)
    {
        ArgumentNullException.ThrowIfNull(suite);

        if (suite.Version != 1)
            throw new InvalidDataException(
                $"Unsupported permutation suite version: {suite.Version}.");

        if (suite.PermutationGroups.Count == 0)
            throw new InvalidDataException(
                "Permutation suite contains no groups.");

        if (suite.Limits.MaxAliasSlots <= 0 ||
            suite.Limits.MaxPermutationsPerTemplate <= 0 ||
            suite.Limits.MaxTotalCases <= 0)
        {
            throw new InvalidDataException(
                "Permutation limits must all be greater than zero.");
        }

        var result = new List<PermutationCase>();

        foreach (var group in suite.PermutationGroups)
        {
            if (string.IsNullOrWhiteSpace(group.Id))
                throw new InvalidDataException(
                    "Every permutation group requires an ID.");

            if (string.IsNullOrWhiteSpace(group.ExpectedSignature))
                throw new InvalidDataException(
                    $"{group.Id}: expected_signature is required.");

            if (string.IsNullOrWhiteSpace(group.Template))
                throw new InvalidDataException(
                    $"{group.Id}: template is required.");

            if (group.MaxCases <= 0)
                throw new InvalidDataException(
                    $"{group.Id}: max_cases must be greater than zero.");

            if (group.Slots.Count == 0 ||
                group.Slots.Count > suite.Limits.MaxAliasSlots)
            {
                throw new InvalidDataException(
                    $"{group.Id}: slot count must be between 1 and " +
                    $"{suite.Limits.MaxAliasSlots}.");
            }

            if (group.Slots.Any(x => x.Value.Count == 0))
                throw new InvalidDataException(
                    $"{group.Id}: empty alias slot.");

            if (group.Slots.Any(x =>
                x.Value.Any(string.IsNullOrWhiteSpace)))
            {
                throw new InvalidDataException(
                    $"{group.Id}: alias slots cannot contain empty values.");
            }

            if (group.Slots.Any(x =>
                x.Value.Distinct(
                    StringComparer.OrdinalIgnoreCase).Count()
                != x.Value.Count))
            {
                throw new InvalidDataException(
                    $"{group.Id}: alias slots must not contain duplicate values.");
            }

            var slots = group.Slots.ToArray();

            if (suite.Limits.DeterministicOrder)
            {
                slots = slots
                    .OrderBy(x => x.Key, StringComparer.Ordinal)
                    .ToArray();
            }

            var cap = Math.Min(
                group.MaxCases,
                suite.Limits.MaxPermutationsPerTemplate);

            var produced = 0;

            Expand(
                0,
                slots,
                new Dictionary<string, string>(StringComparer.Ordinal));

            void Expand(
                int index,
                KeyValuePair<string, List<string>>[] currentSlots,
                Dictionary<string, string> values)
            {
                if (produced >= cap ||
                    result.Count >= suite.Limits.MaxTotalCases)
                    return;

                if (index == currentSlots.Length)
                {
                    var prompt = group.Template;

                    foreach (var pair in values)
                    {
                        prompt = prompt.Replace(
                            "{" + pair.Key + "}",
                            pair.Value,
                            StringComparison.Ordinal);
                    }

                    if (prompt.Contains('{') || prompt.Contains('}'))
                    {
                        throw new InvalidDataException(
                            $"{group.Id}: unresolved template placeholder " +
                            $"in '{prompt}'.");
                    }

                    result.Add(new PermutationCase(
                        group.Id,
                        group.ExpectedSignature,
                        prompt,
                        ++produced));

                    return;
                }

                var slot = currentSlots[index];

                foreach (var alias in slot.Value)
                {
                    values[slot.Key] = alias;

                    Expand(index + 1, currentSlots, values);

                    if (produced >= cap ||
                        result.Count >= suite.Limits.MaxTotalCases)
                        break;
                }

                values.Remove(slot.Key);
            }
        }

        return result;
    }

    public static void WriteJson(
        string path,
        IReadOnlyList<PermutationCase> cases)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(path);
        ArgumentNullException.ThrowIfNull(cases);

        Directory.CreateDirectory(
            Path.GetDirectoryName(Path.GetFullPath(path))!);

        File.WriteAllText(
            path,
            JsonSerializer.Serialize(
                cases,
                new JsonSerializerOptions
                {
                    WriteIndented = true
                }));
    }
}
