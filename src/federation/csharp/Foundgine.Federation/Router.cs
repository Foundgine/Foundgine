using Foundgine.Runtime.Configuration;

namespace Foundgine.Federation;

/// <summary>
/// A workflow that can process the intent: the tasks it is processing right now (null = unknown) and the depth of its
/// plan, the longest dependency chain of steps between the subject and the domains (fewer = closer to the domains).
/// </summary>
public sealed record RouteCandidate(string Workflow, int? Running, int Depth, FederatedPlan Plan);

/// <summary>The router's answer: the chosen workflow and its plan, or the reason no route can process the intent.</summary>
public sealed record RouteDecision(string Status, string Message, string? Workflow, FederatedPlan? Plan,
    IReadOnlyList<RouteCandidate> Candidates)
{
    public bool Routed => Workflow is not null;
}

/// <summary>
/// Planning step behind a federation entry. Every route is planned against the intent; the routes that can process it
/// are the candidates. The winner is chosen in this order: the least busy (availability), then the shallowest plan
/// (closest to the domains), then the route listed first. A candidate whose load is unknown never beats one whose
/// load is known.
/// Mirrors the Java <c>Router</c> class. Pure: callers supply the load, so it runs before Temporal starts anything.
/// </summary>
public static class FederatedRouter
{
    public static RouteDecision Route(FederationDefinition federation, FoundgineYamlFederatedEntry entry, string intent,
        IReadOnlySet<string> availableDomains, Func<string, int?> running)
    {
        ArgumentNullException.ThrowIfNull(federation);
        ArgumentNullException.ThrowIfNull(entry);
        ArgumentNullException.ThrowIfNull(running);

        var plans = new List<(string Workflow, FederatedPlan Plan)>();
        foreach (var name in entry.Routes)
        {
            var workflow = federation.Workflow(name)
                ?? throw new InvalidOperationException($"Entry '{entry.Name}' routes to unknown workflow '{name}'.");
            plans.Add((name, FederatedPlanner.Plan(federation, workflow, intent, availableDomains)));
        }

        var able = plans.Where(p => p.Plan.Planned).ToArray();
        if (able.Length == 0)
        {
            // Surface a clarification if any route asked for one; otherwise the first route's explanation.
            var reported = plans.FirstOrDefault(p => p.Plan.Status == "NEEDS_CLARIFICATION");
            if (reported.Plan is null) reported = plans[0];
            return new RouteDecision(reported.Plan.Status, reported.Plan.Message, null, reported.Plan, []);
        }

        // Load is only read when there is a real choice to make.
        var candidates = able.Select(p => new RouteCandidate(p.Workflow, able.Length == 1 ? null : running(p.Workflow), Depth(p.Plan), p.Plan)).ToArray();
        var chosen = Choose(candidates);
        return new RouteDecision("ROUTED", $"Routed to '{chosen.Workflow}'.", chosen.Workflow, chosen.Plan, candidates);
    }

    /// <summary>Least busy, then shallowest plan, then the earliest candidate (candidates are in route order).</summary>
    public static RouteCandidate Choose(IReadOnlyList<RouteCandidate> candidates)
    {
        var chosen = candidates[0];
        foreach (var candidate in candidates.Skip(1))
            if (Better(candidate, chosen)) chosen = candidate; // strict: a full tie keeps the earlier route
        return chosen;
    }

    private static bool Better(RouteCandidate candidate, RouteCandidate chosen)
    {
        var load = (candidate.Running ?? int.MaxValue).CompareTo(chosen.Running ?? int.MaxValue);
        if (load != 0) return load < 0;
        return candidate.Depth < chosen.Depth;
    }

    /// <summary>Longest chain of dependent steps in the plan; a plan whose steps all hit domains directly has depth 1.</summary>
    public static int Depth(FederatedPlan plan)
    {
        var byId = plan.Steps.ToDictionary(s => s.Id, StringComparer.Ordinal);
        var memo = new Dictionary<string, int>(StringComparer.Ordinal);
        int Visit(FederatedStep step, HashSet<string> path)
        {
            if (memo.TryGetValue(step.Id, out var known)) return known;
            if (!path.Add(step.Id)) return 1; // a cycle is rejected by the planner; never loop here
            var deepest = 0;
            foreach (var dependency in step.DependsOn)
                if (byId.TryGetValue(dependency, out var parent)) deepest = Math.Max(deepest, Visit(parent, path));
            path.Remove(step.Id);
            return memo[step.Id] = deepest + 1;
        }
        return plan.Steps.Count == 0 ? 0 : plan.Steps.Max(s => Visit(s, new HashSet<string>(StringComparer.Ordinal)));
    }
}

/// <summary>Counts the tasks a workflow is processing in this process (default load source for in-process hosts).</summary>
public sealed class InFlightLoad
{
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, int> counts = new(StringComparer.Ordinal);

    public int Running(string workflow) => counts.TryGetValue(workflow, out var n) ? n : 0;

    public IDisposable Begin(string workflow)
    {
        counts.AddOrUpdate(workflow, 1, (_, n) => n + 1);
        return new Scope(this, workflow);
    }

    private sealed class Scope(InFlightLoad owner, string workflow) : IDisposable
    {
        private int done;
        public void Dispose()
        {
            if (Interlocked.Exchange(ref done, 1) == 0) owner.counts.AddOrUpdate(workflow, 0, (_, n) => Math.Max(0, n - 1));
        }
    }
}
