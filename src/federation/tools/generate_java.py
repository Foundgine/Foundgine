#!/usr/bin/env python3
"""Generate the Java (Maven) side of the federation solution of a definition set from the federation YAML.

Output (relative to the language folder, normally codegen/output/<domain.name>/java):

    pom.xml                                aggregator: Foundgine version, Java release, modules
    shared/<domain>-federation/            GENERIC code copied from src/federation/java plus GeneratedFederationCatalog.java
    services/<service-id>/                 one Maven module per owner service; Main starts the generic owner write API for that service

Services that are stitching workers (a `composition`) get a Temporal + Kafka worker module (generic code from
src/federation/java-stitching plus a generated Main naming the service and the owner write APIs it snapshots).

usage: generate_java.py [--out DIR] [--catalogs DIR] [--check]
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[3]
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import generate_csharp as common  # noqa: E402  (shared YAML model and helpers)
import generate_tests as tests  # noqa: E402  (contract tests of the generated solution)
from generate_csharp import GenerationError, lf, replace_once  # noqa: E402
from foundgine_aot import java_string as jstr, write_outputs  # noqa: E402

SRC = ROOT / "src/federation/java/src/main/java"
STITCHING = ROOT / "src/federation/java-stitching/src/main/java"
KAFKA = "3.9.1"
GUAVA = "33.8.0-android"  # temporal-sdk ships 33.4.x-android (GHSA-xxph-c9ww-hj94); pinned in the generated pom
MICROMETER = "1.16.9"  # temporal-sdk ships 1.9.x (GHSA-g3pr-3p32-fp23)
REPO_JAVA = "../../../../src/java"  # the Foundgine Java modules, seen from codegen/output/<domain>/java
RELEASE = "21"  # federation host compatibility floor
_PARENT_POM = (ROOT / "src/java/pom.xml").read_text(encoding="utf-8")
TEMPORAL = re.search(r"<temporal-sdk.version>([^<]+)<", _PARENT_POM).group(1)
JUNIT = re.search(
    r"<junit.version>([^<]+)<", (ROOT / "src/java/pom.xml").read_text(encoding="utf-8")
).group(1)
POSTGRES = re.search(
    r"<postgresql.version>([^<]+)<",
    (ROOT / "src/java/pom.xml").read_text(encoding="utf-8"),
).group(1)

GENERATED_PATHS = """\
package com.foundgine.federation;

import java.nio.file.Files;
import java.nio.file.Path;

/** Locates the YAML definitions and the generated sync plan next to the generated solution, or in this repository. Generated; do not edit. */
public final class GeneratedPaths {
    private GeneratedPaths() {}

    private static Path find(String... candidates) {
        for (var start : new Path[] { Path.of("").toAbsolutePath() }) {
            for (Path dir = start; dir != null; dir = dir.getParent()) {
                for (var candidate : candidates) {
                    var path = dir.resolve(candidate);
                    if (Files.exists(path)) return path;
                }
            }
        }
        return null;
    }

    /** The definitions root (the folder holding integration/enterprise.yaml). */
    public static String definitions() {
        var marker = find("definitions/integration/enterprise.yaml", "codegen/input/@SET@/definitions/integration/enterprise.yaml", "codegen/input/@SET@/definitions/integration/enterprise.yaml");
        return marker == null ? "definitions" : marker.getParent().getParent().toString();
    }

    /** The generated sync plan (sync/sync-plan.v1.json beside the solution, or in codegen/output/ of this repository). */
    public static String syncPlan() {
        var plan = find("sync/sync-plan.v1.json", "codegen/output/@SET@/sync/sync-plan.v1.json");
        return plan == null ? "sync/sync-plan.v1.json" : plan.toString();
    }
}
"""


def artifact(domain: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", domain.lower()).strip("-") + "-federation"


def package_of(service_id: str) -> str:
    return re.sub(r"[^a-z0-9]", "", service_id.lower())


def pom(parent: bool, body: str, group: str, art: str, name: str) -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n<project xmlns="http://maven.apache.org/POM/4.0.0" '
        'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" '
        'xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">\n'
        "  <modelVersion>4.0.0</modelVersion>\n" + body + "</project>\n"
    )


JAVA_JDK = {  # JDK types the generated entry points use -> package (java.lang needs no import)
    "List": "java.util",
    "ArrayList": "java.util",
    "Arrays": "java.util",
    "Map": "java.util",
    "Set": "java.util",
    "Optional": "java.util",
    "Path": "java.nio.file",
    "Files": "java.nio.file",
    "URI": "java.net",
    "Duration": "java.time",
    "Instant": "java.time",
}
_JAVA_PACKAGE = re.compile(r"^package\s+([\w.]+)\s*;", re.M)
_JAVA_TYPE = re.compile(
    r"^\s*(?:public\s+)?(?:final\s+|abstract\s+|sealed\s+)*(?:class|interface|enum|record)\s+([A-Z]\w*)",
    re.M,
)
_JAVA_STRIP = re.compile(r'//[^\n]*|/\*.*?\*/|"(?:[^"\\\n]|\\.)*"', re.S)


def java_type_index(roots: list[pathlib.Path]) -> dict[str, set[str]]:
    """Simple type name -> packages declaring it, over the generic Java sources a generated module may use."""
    index: dict[str, set[str]] = {}
    for root in roots:
        for path in root.rglob("*.java"):
            text = path.read_text(encoding="utf-8")
            package = _JAVA_PACKAGE.search(text)
            if package:
                for name in _JAVA_TYPE.findall(text):
                    index.setdefault(name, set()).add(package.group(1))
    for name, package in JAVA_JDK.items():
        index.setdefault(name, set()).add(package)
    for name in (
        "GeneratedPaths",
        "GeneratedFederationCatalog",
    ):  # emitted by this generator into the shared module
        index.setdefault(name, set()).add("com.foundgine.federation")
    return index


def ensure_imports(code: str, index: dict[str, set[str]]) -> str:
    """Add an `import <package>.<Type>;` for every project or JDK type the file uses without importing or declaring it.

    Types of the file's own package need none; only types resolving to exactly one package are added."""
    package = (_JAVA_PACKAGE.search(code) or [None, ""])[1]
    body = _JAVA_STRIP.sub("", code)
    imported = set(re.findall(r"^import\s+(?:static\s+)?([\w.]+)\s*;", code, re.M))
    simple = {i.rsplit(".", 1)[-1] for i in imported} | set(_JAVA_TYPE.findall(code))
    need = set()
    for name in set(re.findall(r"\b[A-Z]\w*\b", body)) - simple:
        packages = index.get(name) or set()
        if len(packages) == 1 and next(iter(packages)) != package:
            need.add(f"{next(iter(packages))}.{name}")
    if not need:
        return code
    lines = code.split("\n")
    last_import = max(
        (i for i, line in enumerate(lines) if line.startswith("import ")), default=-1
    )
    if last_import >= 0:
        first_import = min(
            i for i, line in enumerate(lines) if line.startswith("import ")
        )
        merged = sorted(imported | need)
        return "\n".join(
            lines[:first_import]
            + [f"import {i};" for i in merged]
            + lines[last_import + 1 :]
        )
    at = next(i for i, line in enumerate(lines) if line.startswith("package ")) + 1
    return "\n".join(
        lines[:at] + [""] + [f"import {i};" for i in sorted(need)] + lines[at:]
    )


def build_files(catalogs: pathlib.Path, model: dict, domain: str) -> dict[str, str]:
    """The Maven solution for the services whose language is java (or both) in `model`; nothing else is emitted."""
    java_services = common.services_in(model, "java")
    if not java_services:
        raise GenerationError(
            "no service is hosted by Java in enterprise.yaml; nothing to generate for Java"
        )
    if not model["sync"]:
        raise GenerationError(
            "the Java output needs `sync` declared in enterprise.yaml (the Java CLI hosts the owner write API)"
        )
    catalog = catalogs / "java/com/foundgine/federation/GeneratedFederationCatalog.java"
    if not catalog.is_file():
        raise GenerationError(f"missing {catalog}; run python codegen/generate.py")
    version = common.repo_version()
    group = "io.foundgine.generated"
    lib = artifact(domain)
    files: dict[str, str] = {}

    for path in sorted(SRC.rglob("*.java")):
        files[f"shared/{lib}/src/main/java/{path.relative_to(SRC).as_posix()}"] = lf(
            path.read_bytes()
        )
    cli = f"shared/{lib}/src/main/java/com/foundgine/federation/FederationCli.java"
    files[cli] = replace_once(
        files[cli],
        '"codegen/output/Customer360/sync/sync-plan.v1.json"',
        "GeneratedPaths.syncPlan()",
        "FederationCli.java",
    )
    files[
        f"shared/{lib}/src/main/java/com/foundgine/federation/GeneratedPaths.java"
    ] = GENERATED_PATHS.replace("@SET@", domain)
    files[
        f"shared/{lib}/src/main/java/com/foundgine/federation/GeneratedFederationCatalog.java"
    ] = lf(catalog.read_bytes())

    deps = (
        "  <dependencies>\n"
        "    <dependency><groupId>io.foundgine</groupId><artifactId>foundgine-core</artifactId><version>${foundgine.version}</version></dependency>\n"
        "    <dependency><groupId>io.foundgine</groupId><artifactId>foundgine-runtime</artifactId><version>${foundgine.version}</version></dependency>\n"
        "    <dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId><version>${postgresql.version}</version><scope>runtime</scope></dependency>\n"
        "    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>${junit.version}</version><scope>test</scope></dependency>\n"
        "  </dependencies>\n"
    )
    files[
        f"shared/{lib}/src/test/java/com/foundgine/federation/ServiceContractTest.java"
    ] = tests.java_contract_test(model, domain)
    parent = (
        f"  <parent>\n    <groupId>{group}</groupId>\n    <artifactId>{domain.lower()}-java</artifactId>\n"
        f"    <version>{version}</version>\n    <relativePath>../../pom.xml</relativePath>\n  </parent>\n"
    )
    files[f"shared/{lib}/pom.xml"] = pom(
        True,
        parent + f"  <artifactId>{lib}</artifactId>\n  <packaging>jar</packaging>\n"
        f"  <name>{domain} federation (generated)</name>\n" + deps,
        group,
        lib,
        domain,
    )

    modules = [f"shared/{lib}"]
    owner_ids = [
        x["id"] for x in model["services"] if x["kind"] == "owner"
    ]  # all owners: a Java worker may snapshot a C# owner
    ports = {
        x["id"]: x["port"] for x in model["services"] if x["port"]
    }  # owner endpoints of every language: workers reach them over HTTP
    index = java_type_index([SRC, STITCHING])
    for svc in java_services:
        sid, pkg = svc["id"], package_of(svc["id"])
        stitching = svc["kind"] != "owner"
        modules.append(f"services/{sid}")
        svc_parent = parent
        if stitching:
            extra = (
                f"    <dependency><groupId>io.temporal</groupId><artifactId>temporal-sdk</artifactId><version>${{temporal-sdk.version}}</version></dependency>\n"
                f"    <dependency><groupId>org.apache.kafka</groupId><artifactId>kafka-clients</artifactId><version>${{kafka.version}}</version></dependency>\n"
            )
            title = f"{sid} stitching worker (asset {svc['asset']['id']})"
        else:
            extra, title = "", f"{sid} owner write API (asset {svc['asset']['id']})"
        files[f"services/{sid}/pom.xml"] = pom(
            True,
            svc_parent
            + f"  <artifactId>{sid}</artifactId>\n  <packaging>jar</packaging>\n"
            f"  <name>{title}</name>\n"
            "  <dependencies>\n"
            f"    <dependency><groupId>{group}</groupId><artifactId>{lib}</artifactId><version>${{project.version}}</version></dependency>\n"
            + extra
            + "  </dependencies>\n"
            "  <build><plugins><plugin>\n    <groupId>org.codehaus.mojo</groupId><artifactId>exec-maven-plugin</artifactId><version>3.5.0</version>\n"
            f"    <configuration><mainClass>com.foundgine.federation.services.{pkg}.Main</mainClass></configuration>\n  </plugin></plugins></build>\n",
            group,
            sid,
            sid,
        )
        main = f"services/{sid}/src/main/java/com/foundgine/federation/services/{pkg}/Main.java"
        if stitching:
            for path in sorted(STITCHING.rglob("*.java")):
                files[
                    f"services/{sid}/src/main/java/{path.relative_to(STITCHING).as_posix()}"
                ] = lf(path.read_bytes())
            workflow = f"services/{sid}/src/main/java/com/foundgine/federation/stitching/StitchingWorkflow.java"
            files[workflow] = replace_once(
                files[workflow],
                'NAME = "customer-health-stitching"',
                f"NAME = {jstr(common.stitching_name(sid))}",
                workflow,
            )
            sources_from = sorted(
                {x["from"] for x in svc["subscriptions"]}
                | {o for o in owner_ids if o != sid}
            )
            entries = []
            for owner in sources_from:
                if owner not in ports:
                    raise GenerationError(
                        f"{sid} subscribes to {owner}, which has no owner write API port"
                    )
                env = "FOUNDGINE_" + re.sub(r"[^A-Za-z0-9]+", "_", owner).upper()
                entries.append(
                    f"            new OwnerEndpoint({jstr(owner)}, {jstr(env)}, {jstr(f'http://localhost:{ports[owner]}')})"
                )
            files[main] = ensure_imports(
                f"package com.foundgine.federation.services.{pkg};\n\n"
                "import com.foundgine.federation.GeneratedPaths;\nimport com.foundgine.federation.stitching.OwnerEndpoint;\n"
                "import com.foundgine.federation.stitching.StitchingWorker;\nimport java.util.List;\n\n"
                f"/** Stitching worker of {sid} (domain '{svc['domain']}', asset '{svc['asset']['id']}'), generated from services.yaml. */\n"
                "public final class Main {\n    private Main() {}\n\n"
                "    public static void main(String[] args) throws Exception {\n"
                f"        System.exit(StitchingWorker.run(args, {jstr(sid)}, List.of(\n"
                + ",\n".join(entries)
                + "),\n"
                "                GeneratedPaths.syncPlan(), GeneratedPaths.definitions()));\n    }\n}\n",
                index,
            )
            readme = (
                common.service_readme(svc)
                .replace(
                    f"dotnet run --project services/{sid} -- worker",
                    f"mvn -pl services/{sid} -am package exec:java -Dexec.args=worker",
                )
                .replace(
                    "(copied to `db/` next to the binary)",
                    "(applied by the worker at start-up)",
                )
            )
        else:
            files[main] = ensure_imports(
                f"package com.foundgine.federation.services.{pkg};\n\n"
                "import com.foundgine.federation.FederationCli;\nimport com.foundgine.federation.GeneratedPaths;\n"
                "import java.util.ArrayList;\nimport java.util.Arrays;\nimport java.util.List;\n\n"
                f"/** Owner write API of {sid} (domain '{svc['domain']}', asset '{svc['asset']['id']}'), generated from services.yaml. */\n"
                "public final class Main {\n    private Main() {}\n\n"
                "    public static void main(String[] args) throws Exception {\n"
                f'        var forwarded = new ArrayList<String>(List.of("api", GeneratedPaths.definitions(), "--service", {jstr(sid)}));\n'
                "        var given = Arrays.asList(args);\n"
                f'        if (!given.contains("--port")) forwarded.addAll(List.of("--port", "{svc["port"]}"));\n'
                "        forwarded.addAll(given);\n"
                "        FederationCli.main(forwarded.toArray(String[]::new));\n    }\n}\n",
                index,
            )
            readme = (
                common.service_readme(svc)
                .replace(
                    "dotnet run --project services/" + sid,
                    f"mvn -pl services/{sid} -am package exec:java",
                )
                .replace(
                    "(copied to `db/` next to the binary)",
                    "(applied by the owner API at start-up)",
                )
            )
        files[f"services/{sid}/README.md"] = readme

    files["pom.xml"] = pom(
        False,
        f"  <groupId>{group}</groupId>\n  <artifactId>{domain.lower()}-java</artifactId>\n  <version>{version}</version>\n  <packaging>pom</packaging>\n"
        f"  <name>{domain} Java solution (generated)</name>\n"
        f"  <description>{domain} federation generated by Foundgine from YAML definitions.</description>\n"
        "  <url>https://foundgine.io/</url>\n"
        "  <licenses><license><name>Apache-2.0</name><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license></licenses>\n"
        "  <scm><url>https://github.com/Foundgine/Foundgine</url><connection>scm:git:https://github.com/Foundgine/Foundgine.git</connection></scm>\n"
        "  <!-- Generated. foundgine-core and foundgine-runtime are the Foundgine modules at foundgine.version. When this folder sits in the\n"
        "       Foundgine repository (codegen/output/<domain>/java) the profile below adds them (and foundgine-core) to this build, so one\n"
        "       `mvn package` builds them first and nothing has to be installed by hand. Copied elsewhere, they are resolved from your repository. -->\n"
        "  <properties>\n"
        f"    <foundgine.version>{version}</foundgine.version>\n    <junit.version>{JUNIT}</junit.version>\n    <postgresql.version>{POSTGRES}</postgresql.version>\n"
        f"    <temporal-sdk.version>{TEMPORAL}</temporal-sdk.version>\n    <kafka.version>{KAFKA}</kafka.version>\n    <guava.version>{GUAVA}</guava.version>\n    <micrometer.version>{MICROMETER}</micrometer.version>\n"
        f"    <maven.compiler.release>{RELEASE}</maven.compiler.release>\n    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>\n  </properties>\n"
        "  <!-- Security pins for transitive dependencies brought in by temporal-sdk (it ships guava 33.4.x-android and micrometer 1.9.x, both in\n"
        "       advisory ranges: GHSA-xxph-c9ww-hj94, GHSA-g3pr-3p32-fp23). Drop these once temporal-sdk's own versions are past the fixes. -->\n"
        "  <dependencyManagement>\n"
        "    <dependencies>\n"
        "      <dependency><groupId>com.google.guava</groupId><artifactId>guava</artifactId><version>${guava.version}</version></dependency>\n"
        "      <dependency><groupId>io.micrometer</groupId><artifactId>micrometer-core</artifactId><version>${micrometer.version}</version></dependency>\n"
        "    </dependencies>\n"
        "  </dependencyManagement>\n"
        "  <modules>\n"
        + "".join(f"    <module>{m}</module>\n" for m in modules)
        + "  </modules>\n"
        "  <profiles>\n    <profile>\n      <id>foundgine-repository</id>\n"
        "      <activation><file><exists>${basedir}/"
        + REPO_JAVA
        + "/pom.xml</exists></file></activation>\n"
        "      <modules>\n"
        + "".join(
            f"        <module>{REPO_JAVA}/{m}</module>\n"
            for m in ("foundgine-core", "foundgine-runtime")
        )
        + "      </modules>\n"
        "    </profile>\n  </profiles>\n",
        group,
        domain,
        domain,
    )
    files["README.md"] = (
        f"# Generated {domain} Java solution\n\nGenerated by `python codegen/generate.py` from `codegen/input/{domain}`. Do not edit.\n\n"
        "```sh\nmvn package -DskipTests\n```\n\n"
        "Inside the Foundgine repository this also builds `foundgine-core` and `foundgine-runtime` first (profile `foundgine-repository`); nothing needs installing by hand.\n\n"
        + "".join(
            f"- `services/{m.split('/')[-1]}`: {'stitching worker (Temporal + Kafka)' if next(x for x in model['services'] if x['id'] == m.split('/')[-1])['kind'] != 'owner' else 'owner write API'}\n"
            for m in modules[1:]
        )
    )
    return files


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--definitions", type=pathlib.Path)
    ap.add_argument("--out", type=pathlib.Path)
    ap.add_argument("--catalogs", type=pathlib.Path)
    a = ap.parse_args()
    common.use(a.definitions)
    try:
        domain = common.domain_name()
        out = (a.out or common.output_root() / "java").resolve()
        model = common.build_model()
        common.select_languages(model, None)
        files = build_files(
            (a.catalogs or common.output_root() / "catalogs").resolve(), model, domain
        )
    except GenerationError as error:
        print(f"generate_java: {error}", file=sys.stderr)
        return 1
    stale = write_outputs(
        {out / rel: text for rel, text in files.items()},
        check=a.check,
        root=out,
        prune=True,
    )
    if stale:
        print(
            "Generated Java solution is stale: " + ", ".join(stale[:10]),
            file=sys.stderr,
        )
        return 1
    print(
        f"Java solution {'is current' if a.check else 'generated'}: {len(files)} files."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
