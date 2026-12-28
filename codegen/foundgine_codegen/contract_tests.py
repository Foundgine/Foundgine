"""definitions/Scenarios.ymal -> C# and Java contract tests, for any contract sample.

    catalog:            # contract kind -> the exact contract names the sample must declare
      Model: [Customer, Order]
    shapes:             # generated entity or evidence type -> field: type ("?" marks optional)
      Customer: {id: uuid, name: "string?"}
    handlers: [TransferFunds]     # host services that get a handler boundary

Generation fails when the declarations and the rest of the YAML disagree. The generated runners then check the compiled
C# and Java against the same declarations. They use no packages:

    dotnet run --project <output>/tests/csharp
    javac -d classes $(find <output>/java <output>/tests/java -name '*.java') && java -cp classes <package>.tests.ScenarioTests

`python codegen/generate_contracts.py --init-tests` writes a first Scenarios.ymal for a sample that has none.
"""

from __future__ import annotations

import pathlib

import yaml

from . import contracts_gen as gen

FILE = "Scenarios.ymal"
KEYS = ("catalog", "shapes", "handlers")


def plural(kind: str) -> str:
    return (
        kind
        if kind.endswith("Metadata")
        else (kind[:-1] + "ies" if kind.endswith("y") else kind + "s")
    )


def actual(contracts) -> dict:
    """What the YAML really declares, in the shape of Scenarios.ymal. Registry entries are left out: they belong to adapters."""
    catalog: dict[str, list[str]] = {}
    for c in contracts:
        if c.kind not in gen.REGISTRY_KINDS:
            catalog.setdefault(c.kind, []).append(c.body["metadata"]["name"])
    return {
        "catalog": {kind: sorted(names) for kind, names in sorted(catalog.items())},
        "shapes": {
            name: {
                f["name"]: f["type"] + ("?" if gen.is_optional(f) else "")
                for f in fields
            }
            for _, name, fields in sorted(
                gen.data_shapes(contracts), key=lambda s: s[1]
            )
        },
        "handlers": sorted(s[0] for s in gen.host_services(contracts)),
    }


def scaffold(contracts) -> str:
    return (
        "# Contract tests of this sample. codegen fails when the YAML disagrees and writes C# and Java runners.\n"
        + yaml.safe_dump(
            actual(contracts), sort_keys=False, allow_unicode=True, width=100
        )
    )


def _differences(expected: dict, found: dict) -> list[str]:
    out = [
        f"unknown key `{k}`; allowed: {', '.join(KEYS)}"
        for k in sorted(set(expected) - set(KEYS))
    ]
    for section in ("catalog", "shapes"):
        want, have = expected.get(section) or {}, found[section]
        for key in sorted(set(want) | set(have)):
            a, b = want.get(key), have.get(key)
            if section == "catalog":
                a = sorted(a or [])
                b = b or []
            if a != b:
                out.append(
                    f"{section}.{key}: Scenarios.ymal says {a or 'nothing'}, the definitions give {b or 'nothing'}"
                )
    if sorted(expected.get("handlers") or []) != found["handlers"]:
        out.append(
            f"handlers: Scenarios.ymal says {expected.get('handlers') or 'none'}, the definitions give {found['handlers'] or 'none'}"
        )
    return out


def render(
    definitions: pathlib.Path, contracts, cs_ns: str, java_pkg: str
) -> dict[str, str]:
    """The test runners, or nothing when the sample declares no tests."""
    path = definitions / FILE
    if not path.is_file():
        return {}
    expected = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    found = actual(contracts)
    differences = _differences(expected, found)
    if differences:
        raise gen.GenerationError(
            f"{FILE} does not match the definitions:\n  " + "\n  ".join(differences)
        )

    cs, java = [], []
    for kind, names in found["catalog"].items():
        label = gen.cs_string(f"catalog.{kind}")
        want_cs = ", ".join(gen.cs_string(n) for n in names)
        cs.append(
            f"Check({label}, Catalog.{plural(kind)}.Select(c => c.Metadata.Name)"
            f".OrderBy(n => n, StringComparer.Ordinal).SequenceEqual(new string[] {{ {want_cs} }}));"
        )
        want_java = ", ".join(gen.java_string(n) for n in names)
        java.append(
            f"check({gen.java_string('catalog.' + kind)}, Catalog.{gen.java_member(plural(kind))}().stream()"
            f".map(c -> c.metadata().name()).sorted().toList().equals(List.of({want_java})));"
        )

    for folder, name, fields in gen.data_shapes(contracts):
        cs_type = f"{cs_ns}.{folder}.{name}"
        java_type = f"{java_pkg}.{folder.lower()}.{name}"
        cs.append(
            f"Check({gen.cs_string(name + ' field count')}, typeof({cs_type}).GetProperties().Length == {len(fields)});"
        )
        java.append(
            f"check({gen.java_string(name + ' field count')}, {java_type}.class.getRecordComponents().length == {len(fields)});"
        )
        for field in fields:
            optional = gen.is_optional(field)
            member = gen.cs_member(name, field["name"])
            scalar = gen.SCALARS[field["type"]][0]
            value_type = (
                scalar not in ("string", "object", "byte[]", "float[]")
                and "<" not in scalar
            )
            type_of = scalar + ("?" if optional and value_type else "")
            label = f"{name}.{field['name']}"
            cs.append(
                f"Check({gen.cs_string(label)}, Property(typeof({cs_type}), {gen.cs_string(member)}, typeof({type_of}), "
                f"required: {'false' if optional else 'true'}));"
            )
            raw = gen.SCALARS[field["type"]][1].split("<")[0]
            java.append(
                f"check({gen.java_string(label)}, component({java_type}.class, "
                f"{gen.java_string(gen.java_member(field['name']))}, {raw}.class));"
            )

    for name, service, version, source, target in gen.host_services(contracts):
        cs.append(
            f"Check({gen.cs_string('handler ' + name)}, {cs_ns}.Services.I{name}Handler.ServiceName == {gen.cs_string(service)} "
            f"&& {cs_ns}.Services.I{name}Handler.ServiceVersion == {gen.cs_string(version)});"
        )
        java.append(
            f"check({gen.java_string('handler ' + name)}, {java_pkg}.services.{name}Handler.SERVICE_NAME.equals({gen.java_string(service)}) "
            f"&& {java_pkg}.services.{name}Handler.SERVICE_VERSION.equals({gen.java_string(version)}));"
        )

    header = gen.HEADER
    program = "\n".join(
        [
            header,
            "#nullable enable",
            "using System;",
            "using System.Linq;",
            "using System.Runtime.CompilerServices;",
            f"using {cs_ns};",
            "",
            "var failures = 0;",
            "var total = 0;",
            "",
            "void Check(string name, bool ok)",
            "{",
            "    total++;",
            "    if (ok) return;",
            "    failures++;",
            '    Console.Error.WriteLine("FAIL " + name);',
            "}",
            "",
            "bool Property(Type owner, string name, Type type, bool required)",
            "{",
            "    var p = owner.GetProperty(name);",
            "    return p is not null && p.PropertyType == type && p.IsDefined(typeof(RequiredMemberAttribute), false) == required;",
            "}",
            "",
            *cs,
            "",
            'Console.WriteLine($"{total - failures}/{total} contract checks passed");',
            "return failures == 0 ? 0 : 1;",
            "",
        ]
    )
    runner = "\n".join(
        [
            header,
            f"package {java_pkg}.tests;",
            "",
            "import java.util.Arrays;",
            "import java.util.List;",
            f"import {java_pkg}.Catalog;",
            "",
            "public final class ScenarioTests {",
            "    private static int total;",
            "    private static int failures;",
            "",
            "    private static void check(String name, boolean ok) {",
            "        total++;",
            "        if (ok) return;",
            "        failures++;",
            '        System.err.println("FAIL " + name);',
            "    }",
            "",
            "    private static boolean component(Class<?> owner, String name, Class<?> type) {",
            "        return Arrays.stream(owner.getRecordComponents()).anyMatch(c -> c.getName().equals(name) && c.getType().equals(type));",
            "    }",
            "",
            # one method per block of checks keeps large samples under the JVM's method size limit
            *[
                line
                for i in range(0, len(java), 200)
                for line in (
                    f"    private static void checks{i // 200}() {{",
                    *("        " + c for c in java[i : i + 200]),
                    "    }",
                    "",
                )
            ],
            "    public static void main(String[] args) {",
            *[f"        checks{i // 200}();" for i in range(0, len(java), 200)],
            '        System.out.println((total - failures) + "/" + total + " contract checks passed");',
            "        if (failures > 0) System.exit(1);",
            "    }",
            "}",
            "",
        ]
    )
    project = (
        '<Project Sdk="Microsoft.NET.Sdk">\n  <!-- Generated contract tests: dotnet run. No packages. -->\n'
        "  <PropertyGroup>\n    <OutputType>Exe</OutputType>\n    <TargetFramework>net10.0</TargetFramework>\n"
        "  </PropertyGroup>\n  <ItemGroup>\n"
        '    <ProjectReference Include="../../csharp/Generated.csproj" />\n  </ItemGroup>\n</Project>\n'
    )
    return {
        "tests/csharp/ScenarioTests.csproj": project,
        "tests/csharp/ScenarioTests.cs": program,
        "tests/java/ScenarioTests.java": runner,
    }
