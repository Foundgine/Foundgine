#!/usr/bin/env python3
"""Generate the C# and Java Customer360 application catalogs from federation YAML declarations."""

from __future__ import annotations
import argparse, pathlib, sys
import yaml

ROOT = pathlib.Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "codegen"))
from foundgine_aot import (
    JAVA_GENERATED_ANNOTATION,
    JAVA_GENERATED_IMPORT,
    csharp_string as cs,
    java_string as jstr,
    render_lines,
    write_outputs,
)

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import definition_sets

# Default output: codegen/output/<set>/catalogs, next to codegen/generate.py (not inside src/).
CS_RELATIVE = pathlib.Path("csharp/GeneratedFederationCatalog.g.cs")
JAVA_RELATIVE = pathlib.Path(
    "java/com/foundgine/federation/GeneratedFederationCatalog.java"
)


def load(path):
    with path.open(encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    ap.add_argument(
        "--definitions",
        type=pathlib.Path,
        default=definition_sets.default_definitions(),
    )
    ap.add_argument(
        "--set",
        dest="set_name",
        help="a sample by name (codegen/input/<n> first, then codegen/input/<n>); same as --definitions with its definitions/ folder",
    )
    ap.add_argument(
        "--out", type=pathlib.Path, help="default: codegen/output/<set>/catalogs"
    )
    a = ap.parse_args()
    DEFS = (
        definition_sets.locate(a.set_name) if a.set_name else a.definitions
    ).resolve()
    SET = definition_sets.name_of(DEFS)
    out = (a.out or definition_sets.OUTPUT_DIR / SET / "catalogs").resolve()
    CS = out / CS_RELATIVE
    JAVA = out / JAVA_RELATIVE
    enterprise = load(DEFS / "integration/enterprise.yaml")
    fed = enterprise["federation"]
    runtime_root = load(DEFS / definition_sets.ROOT_FILE)
    federation = runtime_root.get("extensions", {}).get("foundgine.federation")
    if not federation:
        raise ValueError("federation.yaml must declare extensions.foundgine.federation")
    domains = []
    models = []
    capabilities = []
    refs = {item["id"]: item for item in federation["domains"]}
    for ref in enterprise["domains"]:
        d = load(DEFS / ref["path"] / "domain.yaml")
        m = load(DEFS / ref["path"] / "model.yaml")
        declared = refs.get(ref["name"])
        if declared is None:
            raise ValueError(
                f"Domain {ref['name']} is missing from the Runtime federation declaration"
            )
        expected = {
            (item["name"], item["version"]) for item in declared.get("models", [])
        }
        actual = {(item["name"], item["version"]) for item in m.get("models", [])}
        if expected != actual:
            raise ValueError(
                f"Runtime federation model ownership for {ref['name']} does not match its domain model.yaml"
            )
        domains.append(ref)
        for x in m.get("models", []):
            models.append(
                (
                    ref["name"],
                    x["name"],
                    x["version"],
                    [p["name"] for p in x.get("properties", [])],
                )
            )
        for x in d.get("capabilities", []):
            capabilities.append((ref["name"], x["name"], x["version"], x["model"]))
    # Enforce complete, unique ownership across every model pulled into the Runtime root,
    # including service-owned composite models such as CustomerHealth.
    included_models = set()
    for include in runtime_root.get("include", []):
        included = load(DEFS / include)
        for model in included.get("models", []):
            included_models.add((model["name"], model["version"]))
    declared_owners = {}
    for domain in federation["domains"]:
        for model in domain.get("models", []):
            key = (model["name"], model["version"])
            if key in declared_owners:
                raise ValueError(
                    f"Model {key[0]}@{key[1]} is assigned to both {declared_owners[key]} and {domain['id']}"
                )
            declared_owners[key] = domain["id"]
    if included_models != set(declared_owners):
        missing = sorted(included_models - set(declared_owners))
        unknown = sorted(set(declared_owners) - included_models)
        raise ValueError(
            f"Federation ownership must cover every included model exactly once; unowned={missing}, unknown={unknown}"
        )
    identities = federation.get("identities", [])
    workflows = federation.get("workflows", [])
    if not workflows:
        raise ValueError("Runtime federation must declare at least one workflow")
    fields = []
    for w in workflows:
        fields += [
            (w["name"], x["name"], x["from"])
            for x in w.get("output", {}).get("fields", [])
        ]
    identity_anchors = []
    seen_anchors = set()
    for workflow in workflows:
        subject_identity = next(
            (
                identity
                for identity in identities
                if identity["name"] == workflow["subject"]["identity"]
            ),
            None,
        )
        if subject_identity is None:
            raise ValueError(
                f"Workflow {workflow['name']} references unknown identity {workflow['subject']['identity']}"
            )
        workflow_domains = workflow.get("domains", [])
        anchors = []
        for anchor in subject_identity.get("anchors", []):
            model = next(
                (
                    item
                    for item in models
                    if item[0] == anchor["domain"] and item[1] == anchor["model"]
                ),
                None,
            )
            if model is None:
                raise ValueError(
                    f"Identity anchor {anchor['domain']}/{anchor['model']} references an unknown model"
                )
            anchors.append(
                (anchor["domain"], anchor["model"], model[2], anchor["property"])
            )
        if len(anchors) != len(workflow_domains) or {x[0] for x in anchors} != set(
            workflow_domains
        ):
            raise ValueError(
                f"Workflow {workflow['name']} must have exactly one identity anchor per participating domain"
            )
        for anchor in anchors:
            if anchor not in seen_anchors:
                seen_anchors.add(anchor)
                identity_anchors.append(anchor)
    names = [w["name"] for w in workflows]
    if len(names) != len(set(names)):
        raise ValueError("Federation workflow names must be unique")
    entries = federation.get("entries", [])
    entry_names = [e.get("name") for e in entries]
    if len(entry_names) != len(set(entry_names)):
        raise ValueError("Federation entry names must be unique")
    by_name = {w["name"]: w for w in workflows}
    for entry in entries:
        ename = entry.get("name")
        if not ename:
            raise ValueError("Every federation entry needs a name")
        if ename in by_name:
            raise ValueError(
                f"Entry {ename} has the same name as a workflow; an entry must not route to itself"
            )
        routes = entry.get("routes") or []
        if not routes:
            raise ValueError(f"Entry {ename} must list at least one route")
        if len(routes) != len(set(routes)):
            raise ValueError(f"Entry {ename} lists a route more than once")
        for route in routes:
            if route not in by_name:
                raise ValueError(f"Entry {ename} routes to unknown workflow {route}")
        if len({by_name[r]["subject"]["identity"] for r in routes}) != 1:
            raise ValueError(
                f"Entry {ename} must route to workflows that share one subject identity"
            )
    # Application-specific metadata only; execution/validation remains in Foundgine.Runtime and the hosts.
    c = []
    c += [
        "using System;",
        "using System.Collections.Generic;",
        "using System.Linq;",
        "namespace Foundgine.Federation;",
        "",
        "public static class GeneratedFederationCatalog",
        "{",
    ]
    c += [
        f"    public const string FederationName = {cs(fed['name'])};",
        f"    public const string FederationVersion = {cs(fed['version'])};",
    ]
    c += [
        f'    /// <summary>The default workflow is the first one declared; every workflow is listed in <see cref="Workflows"/>.</summary>',
        f"    public const string WorkflowName = {cs(workflows[0]['name'])};",
        "    /// <summary>What callers address when they name nothing: the first declared entry, else the first workflow.</summary>",
        f"    public const string DefaultTarget = {cs(entries[0]['name'] if entries else workflows[0]['name'])};",
        f"    public const string OutputEntity = {cs(workflows[0]['output']['entity'])};",
        "    public static readonly (string Name, string OutputEntity)[] Workflows =",
        "    [",
    ]
    c += [f"        ({cs(w['name'])}, {cs(w['output']['entity'])})," for w in workflows]
    c += ["    ];"]
    c += [
        "    /// <summary>Public entries: each routes an intent to the least busy workflow that can process it; ties go to the first route.</summary>",
        "    public static readonly (string Name, string[] Routes)[] Entries =",
        "    [",
    ]
    c += [
        f"        ({cs(e['name'])}, new[] {{ {', '.join(cs(r) for r in e['routes'])} }}),"
        for e in entries
    ]
    c += ["    ];"]
    c += [
        "    public static readonly (string Name, string Host, string Endpoint)[] Domains =",
        "    [",
    ]
    c += [
        f"        ({cs(d['name'])}, {cs(d['host'])}, {cs(d['endpoint'])}),"
        for d in domains
    ]
    c += [
        "    ];",
        "    public static readonly (string Domain, string Name, string Version, string[] Properties)[] Models =",
        "    [",
    ]
    c += [
        f"        ({cs(d)}, {cs(n)}, {cs(v)}, new[] {{ {', '.join(cs(p) for p in props)} }}),"
        for d, n, v, props in models
    ]
    c += [
        "    ];",
        "    public static readonly (string Domain, string Name, string Version, string Model)[] Capabilities =",
        "    [",
    ]
    c += [
        f"        ({cs(d)}, {cs(n)}, {cs(v)}, {cs(m)})," for d, n, v, m in capabilities
    ]
    c += [
        "    ];",
        "    public static readonly (string Name, string Canonical, string Owner)[] Identities =",
        "    [",
    ]
    c += [
        f"        ({cs(i['name'])}, {cs(i['canonical'])}, {cs(i['owner'])}),"
        for i in identities
    ]
    c += [
        "    ];",
        "    public static readonly (string Domain, string Model, string Version, string Property)[] IdentityAnchors =",
        "    [",
    ]
    c += [
        f"        ({cs(d)}, {cs(m)}, {cs(v)}, {cs(prop)}),"
        for d, m, v, prop in identity_anchors
    ]
    c += [
        "    ];",
        "    public static readonly (string Workflow, string Name, string From)[] OutputFields =",
        "    [",
    ]
    c += [f"        ({cs(w)}, {cs(n)}, {cs(src)})," for w, n, src in fields]
    c += [
        "    ];",
        "",
        f"    /// <summary>Creates the {SET} host from generated declarations and generic domain endpoints.</summary>",
        "    public static Orchestrator CreateOrchestrator(FederationDefinition definition, IEnumerable<string>? unavailableDomains = null)",
        "    {",
        "        Validate(definition);",
        "        var unavailable = new HashSet<string>(unavailableDomains ?? Array.Empty<string>(), StringComparer.Ordinal);",
        "        var endpoints = definition.Domains.Where(d => !unavailable.Contains(d.Name))",
        "            .Select(d => DomainEndpoints.InProcess(new MemoryDomain(d), definition)).ToArray();",
        "        return new Orchestrator(definition, endpoints);",
        "    }",
        "    /// <summary>Uses independently hosted endpoints and an identity-provider-backed preflight resolver.</summary>",
        "    public static Orchestrator CreateOrchestrator(FederationDefinition definition, IEnumerable<IDomainEndpoint> endpoints, ICallerClaimsResolver callerResolver)",
        "    {",
        "        Validate(definition);",
        "        return new Orchestrator(definition, endpoints, callerResolver);",
        "    }",
        "    public static void Validate(FederationDefinition definition)",
        "    {",
        '        if (definition.Name != FederationName || definition.Version != FederationVersion) throw new InvalidOperationException("Federation YAML does not match generated catalog.");',
        '        if (!definition.Domains.Select(x => x.Name).Order().SequenceEqual(Domains.Select(x => x.Name).Order())) throw new InvalidOperationException("Federation domains are stale; regenerate C# and Java catalogs.");',
        '        foreach (var d in Domains) { var actual = definition.Domain(d.Name) ?? throw new InvalidOperationException($"Missing generated domain {d.Name}.");',
        '            if (actual.Host != d.Host || actual.Endpoint != d.Endpoint) throw new InvalidOperationException($"Generated host binding is stale for {d.Name}.");',
        '            if (!actual.Models.Select(x => x.Name + "@" + x.Version).Order().SequenceEqual(Models.Where(x => x.Domain == d.Name).Select(x => x.Name + "@" + x.Version).Order())) throw new InvalidOperationException($"Generated model/version catalog is stale for {d.Name}.");',
        '            foreach (var model in Models.Where(x => x.Domain == d.Name)) if (actual.Model(model.Name, model.Version) is not { } resolved || !resolved.Properties.Select(x => x.Name).Order().SequenceEqual(model.Properties.Order())) throw new InvalidOperationException($"Generated properties are stale for {d.Name}.{model.Name}@{model.Version}.");',
        '            if (!actual.Capabilities.Select(x => x.Name).Order().SequenceEqual(Capabilities.Where(x => x.Domain == d.Name).Select(x => x.Name).Order())) throw new InvalidOperationException($"Generated capability catalog is stale for {d.Name}."); }',
        '        if (!definition.Identities.Select(x => x.Name).Order().SequenceEqual(Identities.Select(x => x.Name).Order())) throw new InvalidOperationException("Generated identity catalog is stale.");',
        '        var actualAnchors = definition.Identities.SelectMany(x => x.Anchors).Select(x => x.Domain + "|" + x.Model + "|" + x.Version + "|" + x.Property).Order();',
        '        var expectedAnchors = IdentityAnchors.Select(x => x.Domain + "|" + x.Model + "|" + x.Version + "|" + x.Property).Order();',
        '        if (!actualAnchors.SequenceEqual(expectedAnchors)) throw new InvalidOperationException("Generated identity-anchor catalog is stale.");',
        '        if (!definition.Workflows.Select(x => x.Name).Order().SequenceEqual(Workflows.Select(x => x.Name).Order())) throw new InvalidOperationException("Generated workflow catalog is stale.");',
        '        foreach (var declared in Workflows) { var workflow = definition.Workflow(declared.Name)!; if (workflow.OutputEntity != declared.OutputEntity || !workflow.OutputFields.Select(x => x.Name + "|" + x.From).SequenceEqual(OutputFields.Where(x => x.Workflow == declared.Name).Select(x => x.Name + "|" + x.From))) throw new InvalidOperationException($"Generated workflow output catalog is stale for {declared.Name}."); }',
        '        if (definition.Entries.Count != Entries.Length) throw new InvalidOperationException("Generated entry catalog is stale.");',
        '        foreach (var entry in Entries) { var actual = definition.Entry(entry.Name) ?? throw new InvalidOperationException($"Generated entry {entry.Name} is missing from the federation YAML."); if (!actual.Routes.SequenceEqual(entry.Routes)) throw new InvalidOperationException($"Generated entry routes are stale for {entry.Name}."); }',
        "    }",
        "}",
    ]
    csout = render_lines(c, language="csharp")
    j = []
    j += [
        "package com.foundgine.federation;",
        "",
        "import java.util.List;",
        "import java.util.Collection;",
        JAVA_GENERATED_IMPORT,
        "",
        JAVA_GENERATED_ANNOTATION,
        "final class GeneratedFederationCatalog {",
        "    private GeneratedFederationCatalog() {}",
    ]
    j += [
        f"    static final String FEDERATION_NAME = {jstr(fed['name'])};",
        f"    static final String FEDERATION_VERSION = {jstr(fed['version'])};",
        f"    static final String WORKFLOW_NAME = {jstr(workflows[0]['name'])};",
        "    /** What callers address when they name nothing: the first declared entry, else the first workflow. */",
        f"    static final String DEFAULT_TARGET = {jstr(entries[0]['name'] if entries else workflows[0]['name'])};",
        f"    static final String OUTPUT_ENTITY = {jstr(workflows[0]['output']['entity'])};",
        "    record WorkflowDeclaration(String name, String outputEntity) {}",
        "    /** The default workflow is the first one declared; every workflow is listed here. */",
        "    static final List<WorkflowDeclaration> WORKFLOWS = List.of("
        + ", ".join(
            f"new WorkflowDeclaration({jstr(w['name'])}, {jstr(w['output']['entity'])})"
            for w in workflows
        )
        + ");",
    ]
    j += [
        "    record EntryDeclaration(String name, List<String> routes) {}",
        "    /** Public entries: each routes an intent to the least busy workflow that can process it; ties go to the first route. */",
        "    static final List<EntryDeclaration> ENTRIES = List.of("
        + ", ".join(
            f"new EntryDeclaration({jstr(e['name'])}, List.of({', '.join(jstr(r) for r in e['routes'])}))"
            for e in entries
        )
        + ");",
    ]
    j += [
        "    record Domain(String name, String host, String endpoint) {}",
        "    record Model(String domain, String name, String version, List<String> properties) {}",
        "    record Capability(String domain, String name, String version, String model) {}",
        "    record Identity(String name, String canonical, String owner) {}",
        "    record IdentityAnchor(String domain, String model, String version, String property) {}",
        "    record OutputField(String workflow, String name, String from) {}",
    ]
    j += [
        "    static final List<Domain> DOMAINS = List.of("
        + ", ".join(
            f"new Domain({jstr(d['name'])}, {jstr(d['host'])}, {jstr(d['endpoint'])})"
            for d in domains
        )
        + ");"
    ]
    j += [
        "    static final List<Model> MODELS = List.of("
        + ", ".join(
            f"new Model({jstr(d)}, {jstr(n)}, {jstr(v)}, List.of({', '.join(jstr(p) for p in props)}))"
            for d, n, v, props in models
        )
        + ");"
    ]
    j += [
        "    static final List<Capability> CAPABILITIES = List.of("
        + ", ".join(
            f"new Capability({jstr(d)}, {jstr(n)}, {jstr(v)}, {jstr(m)})"
            for d, n, v, m in capabilities
        )
        + ");"
    ]
    j += [
        "    static final List<Identity> IDENTITIES = List.of("
        + ", ".join(
            f"new Identity({jstr(i['name'])}, {jstr(i['canonical'])}, {jstr(i['owner'])})"
            for i in identities
        )
        + ");"
    ]
    j += [
        "    static final List<IdentityAnchor> IDENTITY_ANCHORS = List.of("
        + ", ".join(
            f"new IdentityAnchor({jstr(d)}, {jstr(m)}, {jstr(v)}, {jstr(prop)})"
            for d, m, v, prop in identity_anchors
        )
        + ");"
    ]
    j += [
        "    static final List<OutputField> OUTPUT_FIELDS = List.of("
        + ", ".join(
            f"new OutputField({jstr(w)}, {jstr(n)}, {jstr(src)})"
            for w, n, src in fields
        )
        + ");"
    ]
    j += [
        f"    /** Creates the {SET} host from generated declarations and generic domain endpoints. */",
        "    static Orchestrator createOrchestrator(Definitions.Federation definition, Collection<String> unavailableDomains) {",
        "        validate(definition);",
        "        var unavailable = unavailableDomains == null ? java.util.Set.<String>of() : java.util.Set.copyOf(unavailableDomains);",
        "        var endpoints = definition.domains().stream().filter(d -> !unavailable.contains(d.name()))",
        "            .map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), definition)).toList();",
        "        return new Orchestrator(definition, endpoints);",
        "    }",
        "    /** Uses independently hosted endpoints and an identity-provider-backed preflight resolver. */",
        "    static Orchestrator createOrchestrator(Definitions.Federation definition, Collection<DomainEndpoint> endpoints, CallerClaimsResolver callerResolver) {",
        "        validate(definition);",
        "        return new Orchestrator(definition, List.copyOf(endpoints), callerResolver);",
        "    }",
        "    static void validate(Definitions.Federation definition) {",
        '        if (!definition.name().equals(FEDERATION_NAME) || !definition.version().equals(FEDERATION_VERSION)) throw new IllegalStateException("Federation YAML does not match generated catalog.");',
        '        if (!definition.domains().stream().map(Definitions.Domain::name).sorted().toList().equals(DOMAINS.stream().map(Domain::name).sorted().toList())) throw new IllegalStateException("Federation domains are stale; regenerate C# and Java catalogs.");',
        "        for (var d : DOMAINS) { var actual = definition.domain(d.name());",
        '            if (!actual.host().equals(d.host()) || !actual.endpoint().equals(d.endpoint())) throw new IllegalStateException("Generated host binding is stale for " + d.name());',
        '            if (!actual.models().stream().map(x -> x.name() + "@" + x.version()).sorted().toList().equals(MODELS.stream().filter(x -> x.domain().equals(d.name())).map(x -> x.name() + "@" + x.version()).sorted().toList())) throw new IllegalStateException("Generated model/version catalog is stale for " + d.name());',
        '            for (var model : MODELS.stream().filter(x -> x.domain().equals(d.name())).toList()) if (actual.model(model.name(), model.version()) == null || !actual.model(model.name(), model.version()).properties().stream().map(Definitions.Property::name).sorted().toList().equals(model.properties().stream().sorted().toList())) throw new IllegalStateException("Generated properties are stale for " + d.name() + "." + model.name() + "@" + model.version());',
        '            if (!actual.capabilities().stream().map(Definitions.Capability::name).sorted().toList().equals(CAPABILITIES.stream().filter(x -> x.domain().equals(d.name())).map(Capability::name).sorted().toList())) throw new IllegalStateException("Generated capability catalog is stale for " + d.name()); }',
        '        if (!definition.identities().stream().map(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedIdentity::name).sorted().toList().equals(IDENTITIES.stream().map(Identity::name).sorted().toList())) throw new IllegalStateException("Generated identity catalog is stale.");',
        '        var actualAnchors = definition.identities().stream().flatMap(x -> x.anchors().stream()).map(x -> x.domain() + "|" + x.model() + "|" + x.version() + "|" + x.property()).sorted().toList();',
        '        var expectedAnchors = IDENTITY_ANCHORS.stream().map(x -> x.domain() + "|" + x.model() + "|" + x.version() + "|" + x.property()).sorted().toList();',
        '        if (!actualAnchors.equals(expectedAnchors)) throw new IllegalStateException("Generated identity-anchor catalog is stale.");',
        '        if (!definition.workflows().stream().map(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow::name).sorted().toList().equals(WORKFLOWS.stream().map(WorkflowDeclaration::name).sorted().toList())) throw new IllegalStateException("Generated workflow catalog is stale.");',
        '        for (var declared : WORKFLOWS) { var workflow = definition.workflow(declared.name()); if (!workflow.outputEntity().equals(declared.outputEntity()) || !workflow.outputFields().stream().map(x -> x.name() + "|" + x.from()).toList().equals(OUTPUT_FIELDS.stream().filter(x -> x.workflow().equals(declared.name())).map(x -> x.name() + "|" + x.from()).toList())) throw new IllegalStateException("Generated workflow output catalog is stale for " + declared.name() + "."); }',
        '        if (definition.entries().size() != ENTRIES.size()) throw new IllegalStateException("Generated entry catalog is stale.");',
        '        for (var entry : ENTRIES) { var actual = definition.entry(entry.name()); if (actual == null || !actual.routes().equals(entry.routes())) throw new IllegalStateException("Generated entry routes are stale for " + entry.name() + "."); }',
        "    }",
        "}",
    ]
    jout = render_lines(j, language="java")
    outputs = {CS: csout, JAVA: jout}
    stale = write_outputs(outputs, check=a.check, root=out)
    if stale:
        print(
            "Generated federation code is stale: " + ", ".join(stale), file=sys.stderr
        )
        return 1
    print(
        "Federation C# and Java catalogs "
        + ("are current." if a.check else "generated.")
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
