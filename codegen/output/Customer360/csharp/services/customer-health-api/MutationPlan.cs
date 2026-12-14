using System.Text.Json.Nodes;
using Foundgine.Federation.Sync;

namespace Foundgine.Federation.Stitching;

/// <summary>sync/mutation-plan.v1.json, compiled from integration/mutations.yaml. The Java runtime executes the same file.</summary>
public sealed record MutationPlan(JsonObject Data)
{
    public const string FileName = "mutation-plan.v1.json";

    public static MutationPlan Load(SyncPlan sync)
    {
        var path = System.IO.Path.Combine(sync.GeneratedDirectory, FileName);
        JsonObject data;
        try
        {
            data = JsonNode.Parse(System.IO.File.ReadAllText(path))?.AsObject()
                   ?? throw new PlanException($"{path} is not a JSON object");
        }
        catch (IOException e)
        {
            throw new PlanException($"cannot read {path}: {e.Message}");
        }
        if (data["syncPlanFingerprint"]?.GetValue<string>() != sync.Fingerprint)
            throw new PlanException(FileName + " was generated for another sync plan; regenerate both");
        return new MutationPlan(data);
    }

    public static bool Declared(SyncPlan sync) => System.IO.File.Exists(System.IO.Path.Combine(sync.GeneratedDirectory, FileName));
}
