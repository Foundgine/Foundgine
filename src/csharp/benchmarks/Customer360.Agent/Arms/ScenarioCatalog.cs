using YamlDotNet.Serialization;
using YamlDotNet.Serialization.NamingConventions;
using Foundgine.Benchmarks.Customer360.Contracts;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>
/// Loads the canonical Customer360 scenario corpus used unchanged by every
/// comparison arm. The YAML answer contract is the authoritative source
/// for supported statuses and required response fields.
/// </summary>
public sealed class ScenarioCatalog
{
    [YamlMember(Alias = "version")]
public int Version { get; init; }

[YamlMember(Alias = "name")]
public string Name { get; init; } = "";

[YamlMember(Alias = "asOf")]
public string AsOf { get; init; } = "";

[YamlMember(Alias = "caller")]
public string Caller { get; init; } = "";

[YamlMember(Alias = "answer_contract")]
public AnswerContractDefinition AnswerContract { get; init; } = new();

[YamlMember(Alias = "scenarios")]
public List<ScenarioDefinition> Scenarios { get; init; } = [];

    public static ScenarioCatalog Load(string path)
{
    if (!File.Exists(path))
        throw new FileNotFoundException(
            $"Customer360 scenario catalog was not found: {path}", path);

    var deserializer = new DeserializerBuilder()
        .Build();

    return deserializer.Deserialize<ScenarioCatalog>(
        File.ReadAllText(path))
        ?? throw new InvalidDataException(
            $"Customer360 scenario catalog is empty: {path}");
}

    public IReadOnlyList<Scenario> ValidateAndBuild()
    {
        if (Version != 1)
            throw new InvalidDataException(
                $"Unsupported scenario catalog version: {Version}.");

        if (string.IsNullOrWhiteSpace(Name))
            throw new InvalidDataException(
                "Scenario catalog requires a name.");

        if (string.IsNullOrWhiteSpace(AsOf))
            throw new InvalidDataException(
                "Scenario catalog requires an as-of date.");

        if (string.IsNullOrWhiteSpace(Caller))
            throw new InvalidDataException(
                "Scenario catalog requires a caller.");

        if (Scenarios.Count == 0)
            throw new InvalidDataException("Scenario catalog is empty.");

        if (Scenarios.Any(x => string.IsNullOrWhiteSpace(x.Id)))
            throw new InvalidDataException(
                "Every scenario requires an ID.");

        var duplicateIds = Scenarios
            .GroupBy(x => x.Id, StringComparer.Ordinal)
            .Where(x => x.Count() > 1)
            .Select(x => x.Key)
            .ToArray();

        if (duplicateIds.Length > 0)
            throw new InvalidDataException(
                "Scenario IDs must be unique: " +
                string.Join(", ", duplicateIds));

        if (AnswerContract.Statuses.Count == 0)
            throw new InvalidDataException(
                "answer_contract.statuses must declare at least one status.");

        if (AnswerContract.Statuses.Any(
                string.IsNullOrWhiteSpace))
            throw new InvalidDataException(
                "answer_contract.statuses cannot contain empty values.");

        var allowedStatuses = new HashSet<string>(
            AnswerContract.Statuses,
            StringComparer.Ordinal);

        if (allowedStatuses.Count != AnswerContract.Statuses.Count)
            throw new InvalidDataException(
                "answer_contract.statuses contains duplicate values.");

        if (AnswerContract.RequiredFields.Count == 0)
            throw new InvalidDataException(
                "answer_contract.required_fields must declare required fields.");

        var result = new List<Scenario>(Scenarios.Count);

        foreach (var item in Scenarios)
        {
            if (string.IsNullOrWhiteSpace(item.Prompt))
                throw new InvalidDataException(
                    $"{item.Id}: prompt is required.");

            if (string.IsNullOrWhiteSpace(item.ExpectedStatus))
                throw new InvalidDataException(
                    $"{item.Id}: expected_status is required.");

            if (!allowedStatuses.Contains(item.ExpectedStatus))
                throw new InvalidDataException(
                    $"{item.Id}: unsupported expected status " +
                    $"'{item.ExpectedStatus}'. Allowed statuses: " +
                    string.Join(", ", AnswerContract.Statuses));

            if (item.RequiredDomains.Count == 0)
                throw new InvalidDataException(
                    $"{item.Id}: at least one required domain is necessary.");

            if (item.RequiredDomains.Any(string.IsNullOrWhiteSpace))
                throw new InvalidDataException(
                    $"{item.Id}: required_domains cannot contain empty values.");

            if (item.ExpectedIdentities.Any(string.IsNullOrWhiteSpace))
                throw new InvalidDataException(
                    $"{item.Id}: expected_identities cannot contain empty values.");

            if (item.RequiredTerms.Any(string.IsNullOrWhiteSpace))
                throw new InvalidDataException(
                    $"{item.Id}: required_terms cannot contain empty values.");

            if (item.BaselinePlan.Any(string.IsNullOrWhiteSpace))
                throw new InvalidDataException(
                    $"{item.Id}: baseline_plan cannot contain empty values.");

            result.Add(new Scenario(
                item.Id,
                item.Prompt,
                item.ExpectedStatus,
                item.RequiredDomains,
                item.RequiredTerms,
                item.ExpectedIdentities,
                item.BaselinePlan,
                item.Category,
                item.AcceptedOutcomes.Select(o => allowedStatuses.Contains(o.Status)
                    ? new AcceptedOutcome(o.Status, o.Identities)
                    : throw new InvalidDataException($"{item.Id}: unsupported accepted status '{o.Status}'.")).ToArray()));
        }

        return result;
    }
}

public sealed class AnswerContractDefinition
{
    [YamlMember(Alias = "statuses")]
    public List<string> Statuses { get; init; } = [];

    [YamlMember(Alias = "required_fields")]
    public List<string> RequiredFields { get; init; } = [];
}

public sealed class ScenarioDefinition
{
    [YamlMember(Alias = "id")]
    public string Id { get; init; } = "";

    [YamlMember(Alias = "prompt")]
    public string Prompt { get; init; } = "";

    [YamlMember(Alias = "expected_status")]
    public string ExpectedStatus { get; init; } = "";

    [YamlMember(Alias = "required_domains")]
    public List<string> RequiredDomains { get; init; } = [];

    [YamlMember(Alias = "required_terms")]
    public List<string> RequiredTerms { get; init; } = [];

    [YamlMember(Alias = "expected_identities")]
    public List<string> ExpectedIdentities { get; init; } = [];

    [YamlMember(Alias = "baseline_plan")]
    public List<string> BaselinePlan { get; init; } = [];

    [YamlMember(Alias = "category")]
    public string Category { get; init; } = "business";

    [YamlMember(Alias = "accepted_outcomes")]
    public List<AcceptedOutcomeDefinition> AcceptedOutcomes { get; init; } = [];
}

public sealed class AcceptedOutcomeDefinition
{
    [YamlMember(Alias = "status")]
    public string Status { get; init; } = "";

    [YamlMember(Alias = "identities")]
    public List<string> Identities { get; init; } = [];
}