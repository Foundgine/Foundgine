#!/usr/bin/env python3
"""Generate the complete C# solution under codegen/output/<domain.name> from the federation YAML.

Nothing is written to src/. The generated tree is self-contained and copyable:

    <domain.name>/csharp/                  e.g. Customer360/csharp, from customer360.yaml
      <domain.name>.slnx            solution of everything below
      Directory.Build.props                target framework, Foundgine version, repo-or-NuGet reference switch
      shared/                              GENERIC code, chosen by what the YAML declares
        Foundgine.Federation/              always: engine + GeneratedFederationCatalog.g.cs + GeneratedPaths.g.cs
        Foundgine.Federation.Cli/          always: conformance / ask / serve
        Foundgine.Federation.JwtChecks/    always: JWT resolver self-checks
        Foundgine.Federation.Sync/         when enterprise.yaml declares `sync`
        Foundgine.Federation.Temporal/     when a workflow in the root declares `engine: temporal`
        Foundgine.Federation.Host/         with Temporal: the api / worker host
      services/                            one folder and one project per service (each service owns exactly one asset)
        <service-id>/<service-id>.csproj   owner write API (services that own models) or stitching worker (composite services)

The generic source comes from src/federation/csharp (read only). The YAML is the only input; the sync plan, migrations and
catalogs are read from the sibling generator outputs (run through codegen/generate.py, which orders the steps).

usage: generate_csharp.py [--out DIR] [--catalogs DIR] [--check]
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "codegen"))
from foundgine_aot import csharp_string as cs, render_lines, write_outputs  # noqa: E402

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import definition_sets  # noqa: E402

DEFS = definition_sets.default_definitions()  # replaced by use()
SRC = ROOT / "src/federation/csharp"
OWNER_PORT_OFFSET = (
    definition_sets.OWNER_PORT_OFFSET
)  # owner write API of a domain listens on its query endpoint port + 10 (4801 -> 4811)
SKIP_DIRS = {"bin", "obj"}


class GenerationError(Exception):
    pass


def use(definitions: pathlib.Path | None) -> pathlib.Path:
    """Select the definition set every following step reads."""
    global DEFS
    if definitions is not None:
        DEFS = definitions.resolve()
    return DEFS


def output_root() -> pathlib.Path:
    return definition_sets.OUTPUT_DIR / domain_name()


def load(path: pathlib.Path) -> dict:
    with path.open(encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def lf(data: bytes | str) -> str:
    text = data.decode("utf-8") if isinstance(data, bytes) else data
    return text.replace("\r\n", "\n").lstrip("\ufeff")


def sources(project: str) -> dict[str, str]:
    """Every .cs file of a hand-written generic project, keyed by its path relative to the project."""
    folder = SRC / project
    files = {
        p.relative_to(folder).as_posix(): lf(p.read_bytes())
        for p in sorted(folder.rglob("*.cs"))
        if not SKIP_DIRS & set(p.relative_to(folder).parts)
    }
    if not files:
        raise GenerationError(f"generic source project not found: {folder}")
    return files


def package_block(project: str) -> str:
    """The PackageReference item groups of a source project (comments kept, ProjectReference lines dropped)."""
    text = lf((SRC / project / f"{project}.csproj").read_bytes())
    blocks = []
    for body in re.findall(r"<ItemGroup>\n(.*?)</ItemGroup>", text, re.S):
        if "PackageReference" not in body:
            continue
        kept = [
            line
            for line in body.splitlines()
            if "ProjectReference" not in line and "FrameworkReference" not in line
        ]
        if any("PackageReference" in line for line in kept):
            blocks.append("\n".join(kept))
    return "\n".join(b.rstrip() for b in blocks)


def foundgine_refs(*names: str) -> str:
    """Project references into this repository when the solution sits inside it, NuGet packages otherwise."""
    project = "\n".join(
        f'    <ProjectReference Include="$(FoundgineRepoRoot)src/csharp/Foundgine.{n}/Foundgine.{n}.csproj" />'
        for n in names
    )
    package = "\n".join(
        f'    <PackageReference Include="Foundgine.{n}" Version="$(FoundgineVersion)" />'
        for n in names
    )
    return (
        f"  <ItemGroup Condition=\"'$(FoundgineRepoRoot)' != ''\">\n{project}\n  </ItemGroup>\n"
        f"  <ItemGroup Condition=\"'$(FoundgineRepoRoot)' == ''\">\n{package}\n  </ItemGroup>\n"
    )


def csproj(
    sdk: str,
    root_namespace: str,
    body: str,
    *,
    exe: bool = False,
    assembly: str | None = None,
    comment: str = "",
) -> str:
    props = ([f"    <OutputType>Exe</OutputType>"] if exe else []) + [
        f"    <RootNamespace>{root_namespace}</RootNamespace>"
    ]
    if assembly:
        props.append(f"    <AssemblyName>{assembly}</AssemblyName>")
    head = f"  <!-- {comment} -->\n" if comment else ""
    return (
        f'<Project Sdk="{sdk}">\n{head}  <PropertyGroup>\n'
        + "\n".join(props)
        + "\n  </PropertyGroup>\n"
        + body
        + "</Project>\n"
    )


def item_group(*lines: str) -> str:
    return (
        "  <ItemGroup>\n" + "\n".join(f"    {l}" for l in lines) + "\n  </ItemGroup>\n"
    )


def replace_once(text: str, old: str, new: str, where: str) -> str:
    if text.count(old) != 1:
        raise GenerationError(
            f"{where}: expected exactly one occurrence of {old!r}; the generic source changed, update generate_csharp.py"
        )
    return text.replace(old, new)


def header(lines: list[str]) -> str:
    return render_lines(lines, language="csharp")


# ---------------------------------------------------------------------------------------------------------------- language

LANGUAGES = ("csharp", "java")


def norm_host(value: object) -> str:
    """`java` | `csharp` from a `host:` value (`c#` accepted); anything else is an error."""
    host = str(value or "").strip().lower().replace("c#", "csharp")
    if host not in LANGUAGES:
        raise GenerationError(f"unsupported host {value!r}; use csharp or java")
    return host


def resolve_service_languages(services: list[dict], enterprise: dict) -> None:
    """Set svc['language'] on every service from enterprise.yaml: the `host:` of the service's domain, else the optional
    `serviceHosts: {<service-id>: java|csharp}` map, else (stitching workers, which belong to no query domain) the single
    language shared by the owner services it subscribes to. Leaves None when enterprise.yaml declares no host at all."""
    overrides = enterprise.get("serviceHosts") or {}
    unknown = sorted(set(overrides) - {s["id"] for s in services})
    if unknown:
        raise GenerationError(
            f"enterprise.yaml serviceHosts names unknown service(s): {', '.join(unknown)}"
        )
    by_id = {s["id"]: s for s in services}
    for svc in services:
        if svc["id"] in overrides:
            svc["language"] = norm_host(overrides[svc["id"]])
        elif svc["host"]:
            svc["language"] = norm_host(svc["host"])
        else:
            svc["language"] = None
    for svc in services:
        if svc["language"] is not None or svc["kind"] == "owner":
            continue
        sources = {
            by_id[s["from"]]["language"]
            for s in svc["subscriptions"]
            if s["from"] in by_id
        }
        sources.discard(None)
        if len(sources) == 1:
            svc["language"] = sources.pop()
        elif len(sources) > 1:
            raise GenerationError(
                f"{svc['id']} has no host of its own and subscribes to owners hosted in different languages; "
                f"declare it in enterprise.yaml, e.g.  serviceHosts: {{{svc['id']}: java}}"
            )


def select_languages(model: dict, choice: str | None) -> list[str]:
    """Apply an explicit choice (csharp | java | both) to the model, or None for `auto` (use each service's host from
    enterprise.yaml). Returns the languages that will be generated. `both` is the only choice that emits a service twice."""
    services = model["services"]
    if choice in (None, "auto"):
        if any(s["language"] is None for s in services):
            return []
        return sorted({s["language"] for s in services})
    if choice == "both":
        for s in services:
            s["language"] = "both"
        return list(LANGUAGES)
    for s in services:
        s["language"] = norm_host(choice)
    return [norm_host(choice)]


def services_in(model: dict, language: str) -> list[dict]:
    return [s for s in model["services"] if s["language"] in (language, "both")]


# ------------------------------------------------------------------------------------------------------------- using lines

_CS_TYPE = re.compile(
    r"\b(?:class|record|struct|interface|enum)\s+(?:struct\s+|class\s+)?([A-Z]\w*)"
)
_CS_NAMESPACE = re.compile(r"^\s*namespace\s+([\w.]+)\s*[;{]?\s*$", re.M)
_CS_STRIP = re.compile(r'//[^\n]*|/\*.*?\*/|\$?@?"(?:[^"\\\n]|\\.)*"', re.S)
CS_EXTERNAL = {  # well-known external types the generated entry points use -> namespace
    "NpgsqlConnection": "Npgsql",
    "NpgsqlDataSource": "Npgsql",
    "NpgsqlCommand": "Npgsql",
    "JsonSerializer": "System.Text.Json",
    "JsonSerializerOptions": "System.Text.Json",
    "JsonDocument": "System.Text.Json",
    "TemporalClient": "Temporalio.Client",
    "TemporalWorker": "Temporalio.Worker",
    "TemporalWorkerOptions": "Temporalio.Worker",
    "WorkflowIdConflictPolicy": "Temporalio.Api.Enums.V1",
}


def csharp_type_index(
    project_sources: dict[str, dict[str, str]],
) -> dict[str, set[str]]:
    """type name -> namespaces declaring it, over the generic projects' sources."""
    index: dict[str, set[str]] = {}
    for files in project_sources.values():
        for text in files.values():
            ns = _CS_NAMESPACE.search(text)
            if not ns:
                continue
            for name in _CS_TYPE.findall(text):
                index.setdefault(name, set()).add(ns.group(1))
    return index


def ensure_usings(
    code: str, index: dict[str, set[str]], own_namespaces: frozenset[str] = frozenset()
) -> str:
    """Add a `using <namespace>;` for every generic or well-known external type the file references and does not import yet.

    Only types that resolve to exactly one namespace are added; the comments and string literals are ignored."""
    body = _CS_STRIP.sub("", code)
    body = re.sub(
        r"^\s*(?:using|namespace)\s+[\w.]+\s*[;{]?\s*$", "", body, flags=re.M
    )  # directives are not uses
    have = set(re.findall(r"^using\s+([\w.]+)\s*;", code, re.M))
    used = set(
        re.findall(r"(?<![\w.])[A-Z]\w*\b", body)
    )  # a name after a dot is a member or already qualified
    own = set(own_namespaces) | set(_CS_NAMESPACE.findall(code))
    visible = {
        ".".join(n.split(".")[:i]) for n in own for i in range(1, len(n.split(".")) + 1)
    }  # a namespace sees its parents
    need: set[str] = set()
    for name in used:
        namespaces = index.get(name) or (
            {CS_EXTERNAL[name]} if name in CS_EXTERNAL else set()
        )
        if len(namespaces) == 1:
            ns = next(iter(namespaces))
            if ns not in have and ns not in visible:
                need.add(ns)
    if not need:
        return code
    lines = code.split("\n")
    last = max(
        (i for i, line in enumerate(lines) if re.match(r"using\s+[\w.]+\s*;", line)),
        default=-1,
    )
    usings = sorted(have | need, key=lambda n: (not n.startswith("System"), n))
    block = [f"using {n};" for n in usings]
    first = min(
        (i for i, line in enumerate(lines) if re.match(r"using\s+[\w.]+\s*;", line)),
        default=0,
    )
    return "\n".join(
        lines[:first] + block + lines[last + 1 :] if last >= 0 else block + [""] + lines
    )


# ---------------------------------------------------------------------------------------------------------------- model


def build_model() -> dict:
    enterprise = load(DEFS / "integration/enterprise.yaml")
    root = load(DEFS / definition_sets.ROOT_FILE)
    services_doc = load(DEFS / enterprise["services"])
    federation = root.get("extensions", {}).get("foundgine.federation") or {}
    if not federation:
        raise GenerationError(
            f"{definition_sets.ROOT_FILE} must declare extensions.foundgine.federation"
        )
    assets = {a["id"]: a for a in services_doc.get("assets", [])}
    endpoints = {d["name"]: d for d in enterprise["domains"]}
    model_domain = {
        (m["name"], m["version"]): d["id"]
        for d in federation["domains"]
        for m in d.get("models", [])
    }
    temporal = any(w.get("engine") == "temporal" for w in root.get("workflows", []))
    sync = bool(enterprise.get("sync"))

    services = []
    for svc in services_doc.get("services", []):
        owned = [tuple(x.split("@", 1)) for x in svc.get("owns", [])]
        domains = {model_domain.get(o) for o in owned}
        if len(domains) != 1 or None in domains:
            raise GenerationError(
                f"service {svc['id']} must own models of exactly one federation domain"
            )
        domain = domains.pop()
        asset = assets.get(svc.get("persistence", {}).get("asset"))
        if asset is None:
            raise GenerationError(f"service {svc['id']} references an unknown asset")
        kind = "stitching" if "composition" in svc else "owner"
        port = None
        if kind == "owner":
            endpoint = endpoints.get(domain)
            if endpoint is None:
                raise GenerationError(
                    f"owner service {svc['id']} needs domain '{domain}' declared in enterprise.yaml"
                )
            port = int(endpoint["endpoint"].rsplit(":", 1)[1]) + OWNER_PORT_OFFSET
        services.append(
            {
                "id": svc["id"],
                "domain": domain,
                "kind": kind,
                "port": port,
                "asset": asset,
                "host": endpoints.get(domain, {}).get("host"),
                "owns": svc.get("owns", []),
                "topic": svc.get("events", {}).get("topic"),
                "subscriptions": svc.get("subscriptions", []),
                "dbContext": svc["persistence"].get("dbContext"),
            }
        )
    if services and not sync:
        raise GenerationError(
            "services are declared but enterprise.yaml declares no `sync` file"
        )
    if any(s["kind"] == "stitching" for s in services) and not temporal:
        raise GenerationError(
            "a composite service needs a workflow with `engine: temporal` in federation.yaml"
        )
    resolve_service_languages(services, enterprise)
    ports = {s["id"]: s["port"] for s in services if s["port"]}
    return {
        "sync": sync,
        "temporal": temporal,
        "services": services,
        "ports": ports,
        "federation": enterprise["federation"],
        "mutations": bool(enterprise.get("mutations")),
    }


def domain_name() -> str:
    try:
        return definition_sets.name_of(DEFS)
    except definition_sets.DefinitionSetError as error:
        raise GenerationError(str(error)) from error


def repo_version() -> str:
    match = re.search(
        r"<VersionPrefix>([^<]+)</VersionPrefix>",
        (ROOT / "Directory.Build.props").read_text(encoding="utf-8"),
    )
    if not match:
        raise GenerationError("Directory.Build.props has no VersionPrefix")
    return match.group(1)


# ---------------------------------------------------------------------------------------------------------------- shared


def generated_paths() -> list[str]:
    name = domain_name()
    return [
        "using System;",
        "using System.IO;",
        "namespace Foundgine.Federation;",
        "",
        "/// <summary>Locates the YAML definitions and the generated sync plan next to the generated solution, or in this repository.</summary>",
        "public static class GeneratedPaths",
        "{",
        "    private static string? Find(string[] relativeCandidates)",
        "    {",
        "        foreach (var start in new[] { AppContext.BaseDirectory, Directory.GetCurrentDirectory() })",
        "            for (var dir = new DirectoryInfo(start); dir is not null; dir = dir.Parent)",
        "                foreach (var relative in relativeCandidates)",
        "                {",
        "                    var candidate = Path.Combine(dir.FullName, relative);",
        "                    if (File.Exists(candidate) || Directory.Exists(candidate)) return candidate;",
        "                }",
        "        return null;",
        "    }",
        "",
        "    /// <summary>The definitions root (the folder holding integration/enterprise.yaml).</summary>",
        "    public static string Definitions() =>",
        '        Find(new[] { "definitions/integration/enterprise.yaml", "codegen/input/'
        + name
        + '/definitions/integration/enterprise.yaml", "codegen/input/'
        + name
        + '/definitions/integration/enterprise.yaml" }) is { } marker',
        "            ? Path.GetDirectoryName(Path.GetDirectoryName(marker))!",
        '            : "definitions";',
        "",
        "    /// <summary>The generated sync plan (sync/sync-plan.v1.json beside the solution, or in codegen/output/ of this repository).</summary>",
        "    public static string SyncPlan() =>",
        '        Find(new[] { "sync/sync-plan.v1.json", "codegen/output/'
        + name
        + '/sync/sync-plan.v1.json" }) ?? "sync/sync-plan.v1.json";',
        "}",
    ]


def shared_projects(
    model: dict, catalogs: pathlib.Path
) -> tuple[dict[str, str], list[str]]:
    """(files relative to the output root, project paths) for the generic projects selected by the YAML."""
    files: dict[str, str] = {}
    projects: list[str] = []

    def add(project: str, csproj_text: str, source_files: dict[str, str]) -> None:
        for rel, text in source_files.items():
            files[f"shared/{project}/{rel}"] = text
        files[f"shared/{project}/{project}.csproj"] = csproj_text
        projects.append(f"shared/{project}/{project}.csproj")

    catalog = catalogs / "csharp/GeneratedFederationCatalog.g.cs"
    if not catalog.is_file():
        raise GenerationError(f"missing {catalog}; run python codegen/generate.py")
    core_files = sources("Foundgine.Federation")
    core_files["GeneratedFederationCatalog.g.cs"] = lf(catalog.read_bytes())
    core_files["GeneratedPaths.g.cs"] = header(generated_paths())
    add(
        "Foundgine.Federation",
        csproj(
            "Microsoft.NET.Sdk",
            "Foundgine.Federation",
            item_group('<FrameworkReference Include="Microsoft.AspNetCore.App" />')
            + foundgine_refs("Workflow", "Runtime"),
            comment="Federation engine plus the catalog generated from the YAML. Generic code; do not edit.",
        ),
        core_files,
    )

    cli = sources("Foundgine.Federation.Cli")
    add(
        "Foundgine.Federation.Cli",
        csproj(
            "Microsoft.NET.Sdk",
            "Foundgine.Federation.Cli",
            item_group(
                '<FrameworkReference Include="Microsoft.AspNetCore.App" />',
                '<ProjectReference Include="../Foundgine.Federation/Foundgine.Federation.csproj" />',
            ),
            exe=True,
            assembly="federation",
            comment="Command-line runner: conformance, ask, ask-http and domain hosting.",
        ),
        cli,
    )

    jwt = sources("Foundgine.Federation.JwtChecks")
    add(
        "Foundgine.Federation.JwtChecks",
        csproj(
            "Microsoft.NET.Sdk",
            "Foundgine.Federation.JwtChecks",
            item_group(
                '<Compile Include="../Foundgine.Federation/CallerClaimsResolver.cs" />',
                '<Compile Include="../Foundgine.Federation/JwtCallerClaimsResolver.cs" />',
            ),
            exe=True,
            comment="Self-checks for JwtCallerClaimsResolver; compiles only the resolver and its interface.",
        ),
        jwt,
    )

    if model["sync"]:
        sync_files = sources("Foundgine.Federation.Sync")
        # the default plan lookup must search this set's output folder, not Customer360's
        sync_files["Federation.cs"] = replace_once(
            sync_files["Federation.cs"],
            '?? "Customer360"',
            f"?? {cs(domain_name())}",
            "Sync/Federation.cs",
        )
        add(
            "Foundgine.Federation.Sync",
            csproj(
                "Microsoft.NET.Sdk",
                "Foundgine.Federation.Sync",
                item_group(
                    '<Compile Include="../Foundgine.Federation/Yaml.cs" Link="Yaml.cs" />'
                )
                + foundgine_refs("Workflow"),
                comment="Sync runtime: owner writes with a transactional outbox, relay, tenant-scoped projection consumer, migrations, seeding.",
            ),
            sync_files,
        )

    if model["temporal"]:
        add(
            "Foundgine.Federation.Temporal",
            csproj(
                "Microsoft.NET.Sdk",
                "Foundgine.Federation.Temporal",
                item_group(
                    '<FrameworkReference Include="Microsoft.AspNetCore.App" />',
                    '<ProjectReference Include="../Foundgine.Federation/Foundgine.Federation.csproj" />',
                )
                + foundgine_refs("Extensions.Temporal"),
                comment="Temporal hosting of the federated intent workflow.",
            ),
            sources("Foundgine.Federation.Temporal"),
        )
        host = sources("Foundgine.Federation.Host")
        host["Program.cs"] = replace_once(
            host["Program.cs"],
            'options.TaskQueue = "customer360";',
            f"options.TaskQueue = {cs(domain_name().lower())};",
            "Host/Program.cs",
        )
        host["WorkerSecurity.cs"] = replace_once(
            host["WorkerSecurity.cs"],
            '"customer360-worker"',
            cs(domain_name().lower() + "-worker"),
            "Host/WorkerSecurity.cs",
        )
        host["Program.cs"] = replace_once(
            host["Program.cs"],
            '"codegen/input/Customer360/definitions"',
            "GeneratedPaths.Definitions()",
            "Host/Program.cs",
        )
        add(
            "Foundgine.Federation.Host",
            csproj(
                "Microsoft.NET.Sdk.Web",
                "Foundgine.Federation.Host",
                "  <ItemGroup>\n"
                + package_block("Foundgine.Federation.Host")
                + '\n    <ProjectReference Include="../Foundgine.Federation.Temporal/Foundgine.Federation.Temporal.csproj" />\n  </ItemGroup>\n',
                comment="Runnable Temporal host. One build, two roles run as separate processes: `api` and `worker`.",
            ),
            host,
        )
    return files, projects


# ---------------------------------------------------------------------------------------------------------------- services

OWNER_MARKER = "var definitions = FederationDefinitions.Load("


def owner_service(svc: dict, index: dict[str, set[str]]) -> dict[str, str]:
    original = lf((SRC / "Foundgine.Federation.OwnerApi/Program.cs").read_bytes())
    if original.count(OWNER_MARKER) != 1:
        raise GenerationError(
            "OwnerApi/Program.cs changed shape; update generate_csharp.py"
        )
    body = original[original.index(OWNER_MARKER) :]
    body = replace_once(
        body,
        '?? "codegen/input/Customer360/definitions"',
        "?? GeneratedPaths.Definitions()",
        "OwnerApi/Program.cs",
    )
    body = replace_once(
        body,
        '?? "codegen/output/Customer360/sync/sync-plan.v1.json"',
        "?? GeneratedPaths.SyncPlan()",
        "OwnerApi/Program.cs",
    )
    head = (
        f"using System.Text.Json;\nusing Foundgine.Federation;\nusing Foundgine.Federation.Sync;\nusing Npgsql;\n\n"
        f"// Owner write API of {svc['id']} (domain '{svc['domain']}', asset '{svc['asset']['id']}'), generated from services.yaml.\n"
        f"// Usage: [--definitions <dir>] [--plan <sync-plan.v1.json>] [--port n] [--jwt-issuer iss --jwt-audience aud --jwks-uri url]\n"
        f"// Environment: the connection string of the asset (see README.md).\n"
        f"string? Option(string name) => Array.IndexOf(args, name) is var i && i >= 0 && i + 1 < args.Length ? args[i + 1] : null;\n\n"
        f"const string serviceId = {cs(svc['id'])};\nconst string domain = {cs(svc['domain'])};\nconst int defaultPort = {svc['port']};\n"
    )
    body = body.replace("serviceId!", "serviceId")
    return {"Program.cs": ensure_usings(head + body, index)}


def pin_temporal_workflow(code: str) -> str:
    """Make `Workflow.` mean Temporalio.Workflows.Workflow inside a file-scoped namespace under Foundgine.

    The generated worker references Foundgine.Federation, which references Foundgine.Workflow, so the namespace
    `Foundgine.Workflow` becomes visible and wins over the `using Temporalio.Workflows;` of the compilation unit
    (a name is looked up in the enclosing namespaces before the file's usings). An alias declared inside the
    namespace is looked up first and removes the clash."""
    alias = "using Workflow = Temporalio.Workflows.Workflow;"
    if alias in code or not re.search(r"(?<![\w.])Workflow\.", _CS_STRIP.sub("", code)):
        return code
    return re.sub(
        r"^(namespace\s+Foundgine\.[\w.]+;[ \t]*)$",
        lambda m: m.group(1) + "\n\n" + alias,
        code,
        count=1,
        flags=re.M,
    )


def stitching_name(service_id: str) -> str:
    """Temporal workflow type, id and task queue of a composite service's worker: customer-health-api -> customer-health-stitching."""
    return re.sub(r"-api$", "", service_id) + "-stitching"


def stitching_service(
    svc: dict, ports: dict[str, int], model: dict, index: dict[str, set[str]]
) -> dict[str, str]:
    files = sources("Foundgine.Federation.Stitching")
    activities = "StitchingActivities.cs"
    files[activities] = replace_once(
        files[activities],
        'ServiceId = "customer-health-api"',
        f"ServiceId = {cs(svc['id'])}",
        activities,
    )
    workflow = "StitchingWorkflow.cs"
    files[workflow] = replace_once(
        files[workflow],
        'Name = "customer-health-stitching"',
        f"Name = {cs(stitching_name(svc['id']))}",
        workflow,
    )
    program = files["Program.cs"]
    plan_default = '?? "codegen/output/Customer360/sync/sync-plan.v1.json"'
    if (
        program.count(plan_default) != 2
    ):  # the worker and the mutations command each load the sync plan
        raise GenerationError(
            "Stitching/Program.cs: expected two sync plan defaults; the generic source changed, update generate_csharp.py"
        )
    program = program.replace(plan_default, "?? GeneratedPaths.SyncPlan()")
    program = replace_once(
        program,
        '?? "codegen/input/Customer360/definitions"',
        "?? GeneratedPaths.Definitions()",
        "Stitching/Program.cs",
    )
    sources_from = sorted(
        {s["from"] for s in svc["subscriptions"]}
        | {
            s["id"]
            for s in model["services"]
            if s["kind"] == "owner" and s["id"] != svc["id"]
        }
    )
    owners = ["var ownerEndpoints = new[]", "{"]
    for owner in sources_from:
        if owner not in ports:
            raise GenerationError(
                f"{svc['id']} subscribes to {owner}, which has no owner write API port"
            )
        env = "FOUNDGINE_" + re.sub(r"[^A-Za-z0-9]+", "_", owner).upper()
        owners.append(
            f"    ({cs(owner)}, {cs(env)}, {cs(f'http://localhost:{ports[owner]}')}),"
        )
    owners.append("};")
    program, count = re.subn(
        r"var ownerEndpoints = new\[\]\n\{.*?\n\};",
        lambda _: "\n".join(owners),
        program,
        count=1,
        flags=re.S,
    )
    if count != 1:
        raise GenerationError(
            "Stitching/Program.cs ownerEndpoints block changed shape; update generate_csharp.py"
        )
    files["Program.cs"] = ensure_usings(program, index)
    for (
        name,
        text,
    ) in (
        files.items()
    ):  # every generic source of the worker keeps (or gains) the usings it needs
        if name != "Program.cs":
            own = frozenset(re.findall(r"^namespace\s+([\w.]+)", text, re.M))
            files[name] = pin_temporal_workflow(ensure_usings(text, index, own))
    return files


def service_projects(
    model: dict, index: dict[str, set[str]]
) -> tuple[dict[str, str], list[str]]:
    files: dict[str, str] = {}
    projects: list[str] = []
    for svc in services_in(model, "csharp"):
        sid = svc["id"]
        base = f"services/{sid}"
        core = '<ProjectReference Include="../../shared/Foundgine.Federation/Foundgine.Federation.csproj" />'
        sync = '<ProjectReference Include="../../shared/Foundgine.Federation.Sync/Foundgine.Federation.Sync.csproj" />'
        migrations = f'<Content Include="../../../sync/db/{sid}/*.sql" Link="db/%(Filename)%(Extension)" CopyToOutputDirectory="PreserveNewest" />'
        if svc["kind"] == "owner":
            text = csproj(
                "Microsoft.NET.Sdk.Web",
                f"Foundgine.Federation.Services.{pascal(sid)}",
                "  <ItemGroup>\n"
                + package_block("Foundgine.Federation.OwnerApi")
                + f"\n    {core}\n    {sync}\n    {migrations}\n  </ItemGroup>\n",
                assembly=sid,
                comment=f"Owner write API of {sid}: entity change + outbox event in one transaction (asset {svc['asset']['id']}).",
            )
            code = owner_service(svc, index)
        else:
            text = csproj(
                "Microsoft.NET.Sdk",
                "Foundgine.Federation.Stitching",
                "  <ItemGroup>\n"
                + package_block("Foundgine.Federation.Stitching")
                + f"\n    {core}\n    {sync}\n    {migrations}\n  </ItemGroup>\n",
                exe=True,
                assembly=sid,
                comment=f"Stitching worker of {sid}: a Temporal workflow that keeps the composite up to date (asset {svc['asset']['id']}).",
            )
            code = stitching_service(svc, model["ports"], model, index)
        files[f"{base}/{sid}.csproj"] = text
        for rel, source in code.items():
            files[f"{base}/{rel}"] = source
        files[f"{base}/README.md"] = service_readme(svc, mutations=model["mutations"])
        projects.append(f"{base}/{sid}.csproj")
    return files, projects


def pascal(name: str) -> str:
    return "".join(
        part.capitalize() for part in re.split(r"[^A-Za-z0-9]+", name) if part
    )


def secret_env(ref: str) -> str:
    return (
        "FOUNDGINE_SECRET_"
        + re.sub(r"[^A-Za-z0-9]+", "_", ref.removeprefix("secrets/")).upper()
    )


def service_readme(svc: dict, *, mutations: bool = False) -> str:
    asset = svc["asset"]
    env = secret_env(asset["connectionStringRef"])
    lines = [
        f"# {svc['id']}",
        "",
        f"Generated from `codegen/input/{domain_name()}/integration/services.yaml`. Do not edit.",
        "",
        f"- Asset: `{asset['id']}` ({asset['kind']}), connection string in `{env}`",
        f"- Owns: {', '.join(f'`{m}`' for m in svc['owns'])}",
        f"- Domain: `{svc['domain']}`"
        + (
            f" (declared host in enterprise.yaml: `{svc['host']}`)"
            if svc["host"]
            else ""
        ),
        f"- Events topic: `{svc['topic']}`",
        f"- Migrations: `../../../sync/db/{svc['id']}/` (copied to `db/` next to the binary)",
    ]
    if svc["kind"] == "owner":
        lines += [
            f"- Listens on: `http://localhost:{svc['port']}`",
            "",
            "```sh",
            f"dotnet run --project services/{svc['id']}",
            "```",
        ]
    else:
        subs = ", ".join(
            f"`{s['model']}` from `{s['from']}`" for s in svc["subscriptions"]
        )
        lines += [
            f"- Subscribes to: {subs}",
            "",
            "```sh",
            f"dotnet run --project services/{svc['id']} -- worker",
            "```",
        ]
        if mutations:
            lines += [
                "",
                "Federated mutations (`integration/mutations.yaml`): `POST /api/mutations` and `GET /api/mutations/{id}`, with a Temporal worker for the saga.",
                "Needs PostgreSQL, Temporal and the owner write APIs running, and `FOUNDGINE_OPERATOR_TOKEN` (the credential of one tenant).",
                "",
                "```sh",
                f"dotnet run --project services/{svc['id']} -- mutations --port 4819",
                "```",
            ]
    return "\n".join(lines) + "\n"


# ---------------------------------------------------------------------------------------------------------------- solution


def generic_type_index() -> dict[str, set[str]]:
    """Type -> namespace index over every generic C# project a generated service may reference."""
    names = [
        "Foundgine.Federation",
        "Foundgine.Federation.Sync",
        "Foundgine.Federation.Stitching",
        "Foundgine.Federation.OwnerApi",
    ]
    index = csharp_type_index({n: sources(n) for n in names if (SRC / n).is_dir()})
    index.setdefault("GeneratedPaths", set()).add(
        "Foundgine.Federation"
    )  # emitted by this generator (GeneratedPaths.g.cs)
    return index


def build_files(catalogs: pathlib.Path, model: dict | None = None) -> dict[str, str]:
    """The C# solution for the services whose language is csharp (or both) in `model`; nothing else is emitted."""
    if model is None:
        model = build_model()
        select_languages(model, None)
    if not services_in(model, "csharp"):
        raise GenerationError(
            "no service is hosted by C# in enterprise.yaml; nothing to generate for C#"
        )
    files, projects = shared_projects(model, catalogs)
    service_files, service_paths = service_projects(model, generic_type_index())
    files.update(service_files)
    if model[
        "sync"
    ]:  # contract tests of the generated services (metadata only), same assertions as the Java solution
        import generate_tests as tests

        files["shared/Foundgine.Federation.Tests/Foundgine.Federation.Tests.csproj"] = (
            tests.CSHARP_TEST_CSPROJ
        )
        files["shared/Foundgine.Federation.Tests/ServiceContractTests.cs"] = (
            tests.csharp_contract_tests(model, domain_name())
        )
        projects.append(
            "shared/Foundgine.Federation.Tests/Foundgine.Federation.Tests.csproj"
        )

    version = repo_version()
    files["Directory.Build.props"] = (
        "<Project>\n  <!-- Generated. FoundgineRepoRoot is set when this folder sits in the Foundgine repository (project references);\n"
        "       otherwise Foundgine.Workflow and Foundgine.Runtime come from NuGet at FoundgineVersion. Foundgine.Extensions.Temporal\n"
        "       is not published as a package and needs the repository. -->\n  <PropertyGroup>\n"
        "    <TargetFramework>net10.0</TargetFramework>\n    <ImplicitUsings>enable</ImplicitUsings>\n    <Nullable>enable</Nullable>\n"
        "    <LangVersion>latest</LangVersion>\n    <IsPackable>false</IsPackable>\n"
        f"    <FoundgineVersion Condition=\"'$(FoundgineVersion)' == ''\">{version}</FoundgineVersion>\n"
        "    <FoundgineRepoRoot Condition=\"'$(FoundgineRepoRoot)' == '' And Exists('$(MSBuildThisFileDirectory)../../../../src/csharp/Foundgine.Runtime/Foundgine.Runtime.csproj')\">"
        "$([MSBuild]::NormalizeDirectory('$(MSBuildThisFileDirectory)', '..', '..', '..', '..'))</FoundgineRepoRoot>\n  </PropertyGroup>\n"
        "  <!-- Project metadata (assembly info and, if you pack, the package). -->\n  <PropertyGroup>\n"
        f"    <Product>{domain_name()} federation</Product>\n    <Description>{domain_name()} federation generated by Foundgine from YAML definitions.</Description>\n"
        "    <Authors>Foundgine</Authors>\n    <Company>Foundgine</Company>\n    <Version>$(FoundgineVersion)</Version>\n"
        "    <PackageLicenseExpression>Apache-2.0</PackageLicenseExpression>\n    <PackageProjectUrl>https://foundgine.io/</PackageProjectUrl>\n"
        "    <RepositoryType>git</RepositoryType>\n    <RepositoryUrl>https://github.com/Foundgine/Foundgine</RepositoryUrl>\n  </PropertyGroup>\n</Project>\n"
    )

    shared = [p for p in projects]
    solution = (
        ["<Solution>", '  <Folder Name="/shared/">']
        + [f'    <Project Path="{p}" />' for p in shared]
        + ["  </Folder>", '  <Folder Name="/services/">']
        + [f'    <Project Path="{p}" />' for p in service_paths]
        + ["  </Folder>", "</Solution>"]
    )
    files[f"{domain_name()}.slnx"] = "\n".join(solution) + "\n"

    files["README.md"] = solution_readme(model, projects, service_paths)
    return files


def solution_readme(model: dict, projects: list[str], service_paths: list[str]) -> str:
    lines = [
        f"# Generated {domain_name()} C# solution",
        "",
        f"Generated by `python codegen/generate.py` from `codegen/input/{domain_name()}`. Do not edit; change the YAML and regenerate.",
        "",
        "```sh",
        f"dotnet build {domain_name()}.slnx",
        "```",
        "",
        "Selected from the YAML: `sync` "
        + ("declared" if model["sync"] else "not declared")
        + ", temporal workflow "
        + ("declared" if model["temporal"] else "not declared")
        + ".",
        "",
        "| Folder | Contents |",
        "|---|---|",
    ]
    lines += [f"| `{p.rsplit('/', 1)[0]}` | generic code |" for p in projects]
    for svc in services_in(model, "csharp"):
        lines.append(
            f"| `services/{svc['id']}` | {svc['kind']} service for asset `{svc['asset']['id']}` |"
        )
    lines += [
        "",
        "The hosts find `definitions/` (in the parent folder) and `sync/sync-plan.v1.json` (in `output/`) by walking up from where they run, so copy `output/` as a whole.",
        "Only services whose domain `host:` in `enterprise.yaml` is `csharp` are generated here; the others are in the sibling `java/` solution.",
    ]
    return "\n".join(lines) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    ap.add_argument(
        "--definitions",
        type=pathlib.Path,
        help="default: codegen/input/Customer360/definitions",
    )
    ap.add_argument(
        "--out", type=pathlib.Path, help="default: codegen/output/<domain.name>/csharp"
    )
    ap.add_argument(
        "--catalogs",
        type=pathlib.Path,
        help="default: codegen/output/<domain.name>/catalogs",
    )
    a = ap.parse_args()
    use(a.definitions)
    try:
        out = (a.out or output_root() / "csharp").resolve()
        files = build_files((a.catalogs or output_root() / "catalogs").resolve())
    except GenerationError as error:
        print(f"generate_csharp: {error}", file=sys.stderr)
        return 1
    stale = write_outputs(
        {out / rel: text for rel, text in files.items()},
        check=a.check,
        root=out,
        prune=True,
    )
    if stale:
        print(
            "Generated C# solution is stale: "
            + ", ".join(stale[:10])
            + (" ..." if len(stale) > 10 else ""),
            file=sys.stderr,
        )
        return 1
    print(
        f"C# solution {'is current' if a.check else 'generated'}: {len(files)} files."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
