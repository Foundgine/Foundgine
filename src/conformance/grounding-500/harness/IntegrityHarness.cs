using Foundgine.Federation;

/// <summary>Suite C conditions. Mirrors the Java <c>IntegrityHarness</c>.</summary>
internal static class IntegrityHarness
{
    private const string AsOf = "2026-12-11";
    private const string Base = "Find customers with invoices";

    private enum Fault { None, StaleFingerprint, FailSecondCall }

    private sealed class Probe
    {
        public int Calls;
        public Fault Fault;
        public IReadOnlySet<string>? Claims; // null: the caller's real claims
        public string? Tenant;               // null: the caller's real tenant
    }

    private static FederationDefinition federation = null!;

    public static int Run(string repo)
    {
        federation = FederationDefinitions.Load(Path.Combine(repo, "codegen/input/Customer360/definitions"));
        var checks = new List<(string, Func<string?>)>
        {
            ("DET-001", () => Same(Base, "Find clients with invoices")),
            ("DET-002", () => Same("customers with overdue invoices and open tickets", "customers with open tickets and overdue invoices")),
            ("DET-003", () => Same(Base, "FIND CUSTOMERS WITH INVOICES")),
            ("DET-004", () => Same(Base, "Find customers, with invoices!")),
            ("DET-005", () => Same(Base, "Find customer with invoice")),
            ("DET-009", () => Same(Base, Base)),
            ("DET-010", () => Same("customers with overdue invoices", "customers with overdue invoices")),
            ("DET-014", () => Different("invoices with amount over 100", "invoices with amount over 200")),
            ("DET-015", () => Different(Base, "Find customers with open tickets")),
            ("DET-019", Revoked),
            ("EXE-011", () => FailsClosed(Fault.StaleFingerprint, Base)),
            ("EXE-013", Revoked),
            ("EXE-014", OtherTenant),
            ("EXE-016", () => Same(Base, Base)),
            ("EXE-017", () => Same(Base, Base)),
            ("EXE-018", () => FailsClosed(Fault.FailSecondCall, "customers with overdue invoices and open tickets")),
        };
        return Checks.Run(checks, (total, failed) => $"checked {total}, failed {failed}, NOT_RUN {100 - total}");
    }

    /// <summary>Each ask builds a new orchestrator, so nothing is carried between runtime contexts.</summary>
    private static FederationOutcome Ask(Probe probe, string text)
    {
        var resolver = new OverrideResolver(DomainEndpoints.ForDevelopmentCallers(federation), probe.Tenant, probe.Claims);
        var endpoints = federation.Domains.Select(d => (IDomainEndpoint)new ProbeEndpoint(
            DomainEndpoints.InProcess(new MemoryDomain(d), resolver), call =>
            {
                probe.Calls++;
                if (probe.Fault == Fault.FailSecondCall && probe.Calls == 2) throw new InvalidOperationException("injected domain failure");
                var r = call();
                return probe.Fault == Fault.StaleFingerprint ? r with { Fingerprint = "stale" } : r;
            })).ToArray();
        return GeneratedFederationCatalog.CreateOrchestrator(federation, endpoints, resolver)
            .Ask(GeneratedFederationCatalog.DefaultTarget, text, federation.CallerByName("analyst")!.Token, AsOf);
    }

    private static string Signature(FederationOutcome o) =>
        string.Join(", ", o.Plan!.Steps.Select(s => (s.Excluded ? "not " : "") + (s.Alternative ? "or " : "") + s.Domain + "." + s.Capability)
            .Order(StringComparer.Ordinal))
        + " | " + string.Join(", ", o.Plan.Filters?.Select(f => $"{f.Field} {f.Op} {string.Join("/", f.Values)}") ?? []) + " | " + o.Plan.Threshold;

    private static string Rows(FederationOutcome o) =>
        string.Join("\n", o.Rows.Select(r => string.Join(";", r.Fields.Select(f => $"{f.Key}={f.Value}"))));

    private static string? Same(string first, string second)
    {
        var a = Ask(new Probe(), first);
        var b = Ask(new Probe(), second);
        if (a.Status != "COMPLETED") return $"first request was {a.Status}: {a.Message}";
        if (b.Status != "COMPLETED") return $"second request was {b.Status}: {b.Message}";
        if (Signature(a) != Signature(b)) return $"plans differ: {Signature(a)} / {Signature(b)}";
        return Rows(a) == Rows(b) ? null : "rows differ";
    }

    private static string? Different(string first, string second)
    {
        var a = Ask(new Probe(), first);
        var b = Ask(new Probe(), second);
        if (a.Status != "COMPLETED" || b.Status != "COMPLETED") return $"statuses {a.Status} / {b.Status}";
        return Signature(a) == Signature(b) ? "signature did not change: " + Signature(a) : null;
    }

    /// <summary>Allowed once, then every claim is withdrawn: the next request must be denied without a domain call.</summary>
    private static string? Revoked()
    {
        var before = Ask(new Probe(), Base);
        if (before.Status != "COMPLETED") return "baseline was " + before.Status;
        var probe = new Probe { Claims = new HashSet<string>(StringComparer.Ordinal) };
        var after = Ask(probe, Base);
        if (after.Status != "DENIED") return "expected DENIED, got " + after.Status;
        return probe.Calls == 0 && after.Rows.Count == 0 ? null : $"dispatched {probe.Calls} time(s)";
    }

    private static string? OtherTenant()
    {
        var o = Ask(new Probe { Tenant = "another-tenant" }, Base);
        if (o.Status != "DENIED") return $"expected DENIED, got {o.Status} with {o.Rows.Count} row(s)";
        return o.Rows.Count == 0 ? null : "rows disclosed";
    }

    private static string? FailsClosed(Fault fault, string text)
    {
        var probe = new Probe { Fault = fault };
        try
        {
            return Ask(probe, text).Status == "COMPLETED" ? "completed despite " + fault : null;
        }
        catch (InvalidOperationException e)
        {
            return probe.Calls == 0 ? "failed before the fault was reached: " + e.Message : null;
        }
    }
}
