namespace Foundgine.Federation.Stitching;

/// <summary>One row to write: where it goes and its complete, bound data. <c>Id</c> is the node name, or <c>node[i]</c> when repeated.</summary>
public sealed record Step(string Id, string Service, string Model, IReadOnlyDictionary<string, object?> Data);

/// <summary>The owner refused the request (4xx). Retrying cannot help, so the saga compensates.</summary>
public sealed class StepRejectedException(string message) : Exception(message);

/// <summary>How the saga reaches the owners. Both operations are idempotent for one (mutation, step).</summary>
public interface IStepPort
{
    /// <summary>Writes the row; returns the id of the event it emitted.</summary>
    Task<string> ApplyAsync(string tenant, string mutationId, Step step);

    /// <summary>Undoes an applied step, or bars a not-yet-applied one. True when a row was removed.</summary>
    Task<bool> CompensateAsync(string tenant, string mutationId, Step step);
}

/// <summary>
/// Applies the steps in order. On the first failure it compensates the failed step (its outcome may be unknown) and every
/// applied one, newest first, and goes on past a compensation that fails so that the result names everything left behind.
/// It does no I/O of its own, so it runs inside the Temporal workflow and, in tests, directly.
/// Status: COMPLETED, COMPENSATED or COMPENSATION_FAILED. There is no isolation: readers can see steps before they are undone.
/// </summary>
public static class MutationSaga
{
    public static async Task<Dictionary<string, object?>> RunAsync(
        IStepPort port, string tenant, string mutationId, string mutation, IReadOnlyList<Step> steps)
    {
        var report = new List<Dictionary<string, object?>>();
        foreach (var step in steps)
            report.Add(new Dictionary<string, object?>
            {
                ["id"] = step.Id, ["service"] = step.Service, ["model"] = step.Model, ["status"] = "not_run",
            });
        var result = new Dictionary<string, object?>
        {
            ["mutationId"] = mutationId, ["mutation"] = mutation, ["status"] = "COMPLETED", ["steps"] = report,
        };

        for (var i = 0; i < steps.Count; i++)
        {
            try
            {
                report[i]["eventId"] = await port.ApplyAsync(tenant, mutationId, steps[i]);
                report[i]["status"] = "applied";
            }
            catch (Exception failure)
            {
                report[i]["status"] = "failed";
                report[i]["error"] = Describe(failure);
                result["failure"] = steps[i].Id + ": " + Describe(failure);
                result["status"] = "COMPENSATED";
                for (var j = i; j >= 0; j--) await CompensateAsync(port, tenant, mutationId, steps[j], report[j], result);
                break;
            }
        }
        return result;
    }

    private static async Task CompensateAsync(IStepPort port, string tenant, string mutationId, Step step,
                                              Dictionary<string, object?> entry, Dictionary<string, object?> result)
    {
        try
        {
            var removed = await port.CompensateAsync(tenant, mutationId, step);
            if (removed || (string?)entry["status"] == "applied") entry["status"] = "compensated";
        }
        catch (Exception failure)
        {
            entry["status"] = "compensation_failed";
            entry["error"] = Describe(failure);
            result["status"] = "COMPENSATION_FAILED";
        }
    }

    /// <summary>The innermost message: Temporal wraps the owner's reason in an activity failure.</summary>
    private static string Describe(Exception failure)
    {
        while (failure.InnerException is { } inner && !ReferenceEquals(inner, failure)) failure = inner;
        return failure.Message;
    }
}
