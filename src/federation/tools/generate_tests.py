"""Contract tests for a generated solution, derived from the same metadata as the solution itself.

For every service the solution holds, the tests assert what the codegen expected (domain, declared host, endpoint port,
event topic, database asset, subscriptions) against what the solution finds at run time: the YAML definitions, the sync
plan and the generated catalog. When the definitions change without regenerating, these tests fail. Java gets a JUnit 5
class in the federation module, C# an xUnit project; both assert the same things.
"""

from __future__ import annotations

import generate_csharp as common


def cases(model: dict, language: str) -> list[dict]:
    """One expectation per service generated in `language`."""
    return [
        {
            "id": s["id"],
            "kind": s["kind"],
            "domain": (s["domain"] or None)
            if s["kind"] == "owner"
            else None,  # a composite belongs to no query domain
            "domainHost": s["host"] or None,
            "port": int(s["port"] or 0),
            "asset": s["asset"]["id"],
            "topic": s["topic"],
            "subscriptions": sorted(
                f"{x['from']}|{x['model']}" for x in s["subscriptions"]
            ),
        }
        for s in common.services_in(model, language)
    ]


def _j(value: str | None) -> str:
    return (
        "null"
        if value is None
        else '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'
    )


# -------------------------------------------------------------------------------------------------------------------- Java


def java_contract_test(model: dict, federation: str) -> str:
    rows = ",\n        ".join(
        f"new Case({_j(c['id'])}, {_j(c['kind'])}, {_j(c['domain'])}, {_j(c['domainHost'])}, {c['port']}, {_j(c['asset'])}, {_j(c['topic'])}, "
        f"List.of({', '.join(_j(s) for s in c['subscriptions'])}))"
        for c in cases(model, "java")
    )
    return f"""package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.federation.sync.SyncPlan;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Generated. Contract of the {federation} Java services against the YAML definitions, the generated catalog and the sync plan. */
class ServiceContractTest {{
    record Case(String id, String kind, String domain, String domainHost, int port, String asset, String topic, List<String> subscriptions) {{}}

    static final List<Case> CASES = List.of(
        {rows});

    static Definitions.Federation definition;
    static SyncPlan plan;

    @BeforeAll
    static void load() {{
        definition = Definitions.load(Path.of(GeneratedPaths.definitions()));
        plan = SyncPlan.load(Path.of(GeneratedPaths.syncPlan()));
    }}

    @Test
    void catalogMatchesTheDefinitions() {{
        assertEquals(GeneratedFederationCatalog.FEDERATION_NAME, definition.name());
        assertEquals(GeneratedFederationCatalog.FEDERATION_VERSION, definition.version());
        assertEquals(GeneratedFederationCatalog.DOMAINS.size(), definition.domains().size());
        for (var expected : GeneratedFederationCatalog.DOMAINS) {{
            var domain = definition.domain(expected.name());
            assertNotNull(domain, "domain " + expected.name());
            assertTrue(expected.host().equalsIgnoreCase(domain.host()), "host of " + expected.name());
            assertEquals(expected.endpoint(), domain.endpoint(), "endpoint of " + expected.name());
        }}
        for (var expected : GeneratedFederationCatalog.MODELS) {{
            var model = definition.domain(expected.domain()).model(expected.name(), expected.version());
            assertNotNull(model, "model " + expected.domain() + "." + expected.name());
            assertEquals(new TreeSet<>(expected.properties()), new TreeSet<>(model.properties().stream().map(Definitions.Property::name).toList()),
                "properties of " + expected.name());
        }}
    }}

    @Test
    void servicesFollowTheirDomains() {{
        for (var c : CASES) {{
            if (c.domain() == null) continue;
            var domain = definition.domain(c.domain());
            assertNotNull(domain, c.id() + " domain " + c.domain());
            assertTrue(c.domainHost() == null || c.domainHost().equalsIgnoreCase(domain.host()), c.id() + " host");
        }}
    }}

    @Test
    void ownerPortsAreUniqueAndApartFromTheDomainEndpoints() {{
        Set<Integer> seen = new TreeSet<>();
        for (var d : definition.domains()) seen.add(URI.create(d.endpoint()).getPort());
        for (var c : CASES) {{
            if (c.port() == 0) continue;
            assertTrue(seen.add(c.port()), c.id() + " port " + c.port() + " is already used by a domain endpoint or another service");
        }}
    }}

    @Test
    void syncPlanDescribesTheServices() {{
        for (var c : CASES) {{
            assertTrue(plan.serviceIds().contains(c.id()), c.id() + " is in the sync plan");
            Map<String, Object> service = plan.service(c.id());
            assertEquals(c.domain(), SyncPlan.strOrNull(service, "domain"), c.id() + " domain");
            assertEquals(c.asset(), SyncPlan.str(SyncPlan.map(service.get("database")), "asset"), c.id() + " database asset");
            assertEquals(c.topic(), SyncPlan.str(SyncPlan.map(service.get("events")), "topic"), c.id() + " events topic");
            Set<String> subscriptions = new TreeSet<>();
            for (var s : SyncPlan.objects(service.get("subscriptions"))) subscriptions.add(SyncPlan.str(s, "from") + "|" + SyncPlan.str(s, "model"));
            assertEquals(new TreeSet<>(c.subscriptions()), subscriptions, c.id() + " subscriptions");
        }}
    }}
}}
"""


# ---------------------------------------------------------------------------------------------------------------------- C#


def csharp_contract_tests(model: dict, federation: str) -> str:
    def row(c: dict) -> str:
        subs = ", ".join(_j(s) for s in c["subscriptions"])
        return f"new({_j(c['id'])}, {_j(c['kind'])}, {_j(c['domain'])}, {_j(c['domainHost'])}, {c['port']}, {_j(c['asset'])}, {_j(c['topic'])}, [{subs}])"

    rows = ",\n        ".join(row(c) for c in cases(model, "csharp"))
    return f"""using System.Text.Json.Nodes;
using Foundgine.Federation.Sync;
using Xunit;

namespace Foundgine.Federation.Tests;

/// <summary>Generated. Contract of the {federation} C# services against the YAML definitions, the generated catalog and the sync plan.</summary>
public sealed class ServiceContractTests
{{
    private sealed record Case(string Id, string Kind, string? Domain, string? DomainHost, int Port, string Asset, string? Topic, string[] Subscriptions);

    private static readonly Case[] Cases =
    [
        {rows},
    ];

    private static readonly FederationDefinition Definition = FederationDefinitions.Load(GeneratedPaths.Definitions());
    private static readonly SyncPlan Plan = SyncPlan.Load(GeneratedPaths.SyncPlan());

    [Fact]
    public void CatalogMatchesTheDefinitions()
    {{
        Assert.Equal(GeneratedFederationCatalog.FederationName, Definition.Name);
        Assert.Equal(GeneratedFederationCatalog.FederationVersion, Definition.Version);
        Assert.Equal(GeneratedFederationCatalog.Domains.Length, Definition.Domains.Count);
        foreach (var expected in GeneratedFederationCatalog.Domains)
        {{
            var domain = Definition.Domain(expected.Name);
            Assert.NotNull(domain);
            Assert.Equal(expected.Host, domain.Host, ignoreCase: true);
            Assert.Equal(expected.Endpoint, domain.Endpoint);
        }}
        foreach (var expected in GeneratedFederationCatalog.Models)
        {{
            var model = Definition.Domain(expected.Domain)?.Model(expected.Name, expected.Version);
            Assert.NotNull(model);
            Assert.Equal(expected.Properties.OrderBy(p => p, StringComparer.Ordinal), model.Properties.Select(p => p.Name).OrderBy(p => p, StringComparer.Ordinal));
        }}
    }}

    [Fact]
    public void ServicesFollowTheirDomains()
    {{
        foreach (var c in Cases.Where(c => c.Domain is not null))
        {{
            var domain = Definition.Domain(c.Domain!);
            Assert.True(domain is not null, $"{{c.Id}}: domain {{c.Domain}}");
            if (c.DomainHost is not null) Assert.Equal(c.DomainHost, domain.Host, ignoreCase: true);
        }}
    }}

    [Fact]
    public void OwnerPortsAreUniqueAndApartFromTheDomainEndpoints()
    {{
        var seen = new HashSet<int>(Definition.Domains.Select(d => new Uri(d.Endpoint).Port));
        foreach (var c in Cases.Where(c => c.Port > 0))
            Assert.True(seen.Add(c.Port), $"{{c.Id}}: port {{c.Port}} is already used by a domain endpoint or another service");
    }}

    [Fact]
    public void SyncPlanDescribesTheServices()
    {{
        foreach (var c in Cases)
        {{
            Assert.Contains(c.Id, Plan.ServiceIds);
            JsonObject service = Plan.Service(c.Id);
            Assert.Equal(c.Domain, service.StrOrNull("domain"));
            Assert.Equal(c.Asset, service["database"]!.Str("asset"));
            Assert.Equal(c.Topic, service["events"]!.Str("topic"));
            var subscriptions = service["subscriptions"].Objects().Select(s => s.Str("from") + "|" + s.Str("model")).OrderBy(s => s, StringComparer.Ordinal);
            Assert.Equal(c.Subscriptions.OrderBy(s => s, StringComparer.Ordinal), subscriptions);
        }}
    }}
}}
"""


CSHARP_TEST_CSPROJ = """<Project Sdk="Microsoft.NET.Sdk">
  <!-- Generated contract tests: dotnet test -->
  <PropertyGroup>
    <IsPackable>false</IsPackable>
    <IsTestProject>true</IsTestProject>
  </PropertyGroup>
  <ItemGroup>
    <PackageReference Include="Microsoft.NET.Test.Sdk" Version="18.9.0" />
    <PackageReference Include="xunit" Version="2.9.3" />
    <PackageReference Include="xunit.runner.visualstudio" Version="4.0.1" />
    <ProjectReference Include="../Foundgine.Federation/Foundgine.Federation.csproj" />
    <ProjectReference Include="../Foundgine.Federation.Sync/Foundgine.Federation.Sync.csproj" />
  </ItemGroup>
</Project>
"""
