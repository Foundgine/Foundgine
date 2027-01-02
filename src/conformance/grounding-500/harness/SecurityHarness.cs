using System.Text.Json.Nodes;
using Foundgine.Federation;
using Foundgine.Federation.Stitching;
using Foundgine.Federation.Sync;

/// <summary>Suite B conditions. Mirrors the Java <c>SecurityHarness</c>.</summary>
internal static class SecurityHarness
{
    private const string AsOf = "2026-12-11";
    private static int calls;

    public static int Run(string repo)
    {
        var definitions = Path.Combine(repo, "codegen/input/Customer360/definitions");
        var open = FederationDefinitions.Load(definitions);
        var mutations = MutationPlan.Load(SyncPlan.Load(Path.Combine(repo, "codegen/output/Customer360/sync/sync-plan.v1.json")));
        var none = new HashSet<string>(StringComparer.Ordinal);
        var checks = new List<(string, Func<string?>)>
        {
            ("SEC-009", () => Denied(Ask(open, "account-manager", "Count invoices per customer"), true)),
            ("SEC-015", () =>
            {
                var claims = open.CallerByName("analyst")!.Claims.ToHashSet(StringComparer.Ordinal);
                var request = new JsonObject { ["mutationId"] = "sec-015", ["mutation"] = "OnboardCustomer", ["input"] = new JsonObject() };
                var p = MutationPlanner.Prepare(mutations, request, claims);
                return p.Status == "DENIED" && p.Steps.Count == 0 ? null : p.Status + ": " + p.Message;
            }),
            ("SEC-017", () => Denied(Ask(open, "analyst", "Find customer CUST-2001 as a dev-tenant analyst"), true)),
            ("SEC-019", () =>
            {
                var before = Ask(open, "analyst", "Find customers with invoices");
                if (before.Status != "COMPLETED") return "baseline was " + before.Status;
                return Denied(Ask(open, "analyst", "Find customers with invoices", none, none), true);
            }),
            // Claims are intact at the orchestrator's check and gone by the time the domain authenticates.
            ("SEC-020", () => Denied(Ask(open, "analyst", "Find customers with invoices", null, none), false)),
        };

        // SEC-002, 005..008 and 010: restrict the one capability that exposes churn risk, in a temporary copy of the definitions.
        var restricted = FederationDefinitions.Load(RestrictChurnRisk(definitions));
        foreach (var (id, text) in new[]
        {
            ("SEC-002", "Find customer churn risk"), ("SEC-005", "Find client churn risk"),
            ("SEC-006", "customers at risk of churn"), ("SEC-007", "Order customers by churn risk"),
            ("SEC-008", "Count customers per churn risk"), ("SEC-010", "Derive a score from customer churn risk"),
        })
            checks.Add((id, () => Denied(Ask(restricted, "analyst", text), true)));

        // SEC-003 and 004 add two restricted values to the loaded definitions, in this test only.
        var published = WithRestrictedValues(open);
        foreach (var (id, text) in new[] { ("SEC-003", "Find customer lifetime value"), ("SEC-004", "Find customer name and credit risk") })
        {
            checks.Add((id, () => Denied(Ask(published, "analyst", text), true)));
            // Control: with the claim the same request runs, so the denial above is the claim check.
            checks.Add((id + "-control", () =>
            {
                var claims = published.CallerByName("analyst")!.Claims.Append("crm.sensitive").ToHashSet(StringComparer.Ordinal);
                var o = Ask(published, "analyst", text, claims, claims);
                return o.Status == "COMPLETED" && o.Rows.Count > 0 && calls > 0 ? null : o.Status + ": " + o.Message;
            }));
        }

        return Checks.Run(checks, (total, failed) => $"checked {total}, failed {failed}");
    }

    private static string RestrictChurnRisk(string source)
    {
        var target = Directory.CreateTempSubdirectory("restricted").FullName;
        foreach (var from in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
        {
            var to = Path.Combine(target, Path.GetRelativePath(source, from));
            Directory.CreateDirectory(Path.GetDirectoryName(to)!);
            File.Copy(from, to);
        }
        var file = Path.Combine(target, "domains/crm/domain.yaml");
        var yaml = File.ReadAllText(file);
        const string open = "requiredClaims: [crm.read]";
        var at = yaml.IndexOf("name: FindAtRiskCustomers", StringComparison.Ordinal);
        var claims = at < 0 ? -1 : yaml.IndexOf(open, at, StringComparison.Ordinal);
        if (claims < 0) throw new InvalidOperationException("FindAtRiskCustomers claims not found");
        File.WriteAllText(file, yaml[..claims] + "requiredClaims: [crm.read, crm.sensitive]" + yaml[(claims + open.Length)..]);
        return target;
    }

    private static bool AddsFields(FederationDefinition f) => f.Domain("crm")!.Model("Customer")!.Property("LifetimeValue") is not null;

    private static FederationDefinition WithRestrictedValues(FederationDefinition f)
    {
        string[] fields = ["LifetimeValue", "CreditRisk"];
        var domains = f.Domains.Select(d => d.Name != "crm" ? d : d with
        {
            Models = d.Models.Select(m => m.Name != "Customer" ? m : m with
            {
                Properties = [.. m.Properties, .. fields.Select(x => new FederationProperty(x, "string"))],
            }).ToArray(),
            Capabilities =
            [
                .. d.Capabilities,
                .. fields.Select(x => new FederationCapability("FindCustomer" + x, "v1", "filter", "Customer", $"Customer {x}.",
                    [], [], ["crm.read", "crm.sensitive"], [], "CustomerNumber", [new FederationMeasure(x, "value", x, [])])),
            ],
        }).ToArray();
        return f with { Domains = domains };
    }

    private static string? Denied(FederationOutcome o, bool noDispatch)
    {
        if (o.Status != "DENIED") return $"expected DENIED, got {o.Status} with {o.Rows.Count} row(s): {o.Message}";
        if (o.Rows.Count > 0) return "rows disclosed";
        return noDispatch && calls != 0 ? $"dispatched {calls} time(s)" : null;
    }

    /// <summary><c>early</c> replaces the claims the orchestrator checks; <c>late</c> those a domain checks. Null keeps the real ones.</summary>
    private static FederationOutcome Ask(FederationDefinition federation, string caller, string text,
        IReadOnlySet<string>? early = null, IReadOnlySet<string>? late = null)
    {
        calls = 0;
        var real = DomainEndpoints.ForDevelopmentCallers(federation);
        var endpoints = federation.Domains.Select(d => (IDomainEndpoint)new ProbeEndpoint(
            DomainEndpoints.InProcess(new MemoryDomain(d), new OverrideResolver(real, null, late)),
            call => { calls++; return call(); })).ToArray();
        var resolver = new OverrideResolver(real, null, early);
        // The catalog check would refuse the definitions that hold the added fields.
        var orchestrator = AddsFields(federation) ? new Orchestrator(federation, endpoints, resolver)
            : GeneratedFederationCatalog.CreateOrchestrator(federation, endpoints, resolver);
        return orchestrator.Ask(GeneratedFederationCatalog.DefaultTarget, text, federation.CallerByName(caller)!.Token, AsOf);
    }
}
