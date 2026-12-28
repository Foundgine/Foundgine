#!/usr/bin/env python3
"""Generate the Customer360 solution in the language(s) chosen by the `language` property.

The language of EACH SERVICE comes from the `host:` of its domain in codegen/input/Customer360/integration/enterprise.yaml: a
`java` domain's service is generated only in Java, a `csharp` domain's only in C#. The stitching worker (a composite
service, which belongs to no query domain) follows the owners it subscribes to when they share one language, or the
optional `serviceHosts: {<service-id>: java|csharp}` map in enterprise.yaml. Only the languages that have services are
written. `--language csharp|java|both` overrides it for one run (`both` emits every service twice). The optional `language`
property in codegen/generator.yaml (`csharp | java | both | ask`) is only an explicit override; leave it out (or `auto`) to
use the enterprise.yaml hosts. `ask` prompts (it needs a terminal). Output goes to codegen/output/<domain.name>/:

    csharp/        the C# solution (generate_csharp.py)
    java/          the Maven solution (generate_java.py)
    tests/         scenario tests from scenarios.yaml (generate_scenario_tests.py)
    definitions/   copy of the YAML the hosts read at run time (shared by both languages)
    README.md

Only the languages that have services are written; the folder of any other language is removed.

usage: generate_project.py [--language csharp|java|both|ask] [--out DIR] [--catalogs DIR] [--check]
"""

from __future__ import annotations

import argparse
import pathlib
import sys

import yaml

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(ROOT / "codegen"))
import generate_csharp as cs  # noqa: E402
import generate_java as jv  # noqa: E402
import generate_scenario_tests as scenarios  # noqa: E402
from foundgine_aot import write_outputs  # noqa: E402

CONFIG = ROOT / "codegen" / "generator.yaml"
CHOICES = ("csharp", "java", "both")


def configured() -> str:
    """Explicit override in generator.yaml (csharp | java | both | ask), else `auto`: each service takes the `host:` of its domain."""
    if CONFIG.is_file():
        value = (yaml.safe_load(CONFIG.read_text(encoding="utf-8")) or {}).get(
            "language"
        )
        if value and str(value).strip().lower() != "auto":
            return str(value).strip().lower()
    return "auto"


def resolve(requested: str | None, model: dict) -> list[str]:
    """Apply the language choice to `model` (each service gets its language) and return the languages that will be written."""
    choice = (requested or configured()).strip().lower()
    if choice == "auto":
        languages = cs.select_languages(model, None)
        if languages:
            return languages
        choice = "ask"  # enterprise.yaml declares no host for some service
    if choice == "ask":
        if not sys.stdin.isatty():
            sys.exit(
                f"enterprise.yaml declares no domain host and language is 'ask' but there is no terminal: pass --language csharp|java|both or set `host:` on the domains in {cs.domain_name()}/integration/enterprise.yaml"
            )
        while choice not in CHOICES:
            choice = (
                input("Is the project Java, C# or both? [java/csharp/both]: ")
                .strip()
                .lower()
                .replace("c#", "csharp")
            )
        if input(
            f"Save '{choice}' as the default in codegen/generator.yaml? [y/N] "
        ).strip().lower() in {"y", "yes"}:
            CONFIG.write_text(
                "# Language of the generated project: auto (the host: of each domain in enterprise.yaml) | csharp | java | both | ask (prompt each run, needs a terminal).\n"
                f"language: {choice}\n",
                encoding="utf-8",
            )
    if choice not in CHOICES:
        sys.exit(f"invalid language '{choice}': use csharp, java, both or auto")
    return cs.select_languages(model, choice)


def main() -> int:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument(
        "--language",
        choices=[*CHOICES, "ask"],
        help="override the domain hosts in enterprise.yaml (and `language` in codegen/generator.yaml) for this run",
    )
    ap.add_argument(
        "--definitions",
        type=pathlib.Path,
        help="default: codegen/input/Customer360/definitions",
    )
    ap.add_argument(
        "--out", type=pathlib.Path, help="default: codegen/output/<domain.name>"
    )
    ap.add_argument(
        "--catalogs",
        type=pathlib.Path,
        help="default: codegen/output/<domain.name>/catalogs",
    )
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()
    cs.use(a.definitions)
    try:
        domain = cs.domain_name()
        out = (a.out or cs.output_root()).resolve()
        catalogs = (a.catalogs or cs.output_root() / "catalogs").resolve()
        model = cs.build_model()
        languages = resolve(a.language, model)
        files: dict[str, str] = {}
        if "csharp" in languages:
            files.update(
                {f"csharp/{k}": v for k, v in cs.build_files(catalogs, model).items()}
            )
        if "java" in languages:
            files.update(
                {
                    f"java/{k}": v
                    for k, v in jv.build_files(catalogs, model, domain).items()
                }
            )
        files.update(scenarios.build_files(domain, languages))
    except cs.GenerationError as error:
        print(f"generate_project: {error}", file=sys.stderr)
        return 1
    for path in sorted(
        cs.DEFS.rglob("*.y*ml")
    ):  # the hosts read the same YAML the generators read
        files[f"definitions/{path.relative_to(cs.DEFS).as_posix()}"] = cs.lf(
            path.read_bytes()
        )
    per_service = "".join(
        f"  - `{s['id']}`: {s['language']}\n" for s in model["services"]
    )
    files["README.md"] = (
        f"# {domain}\n\nGenerated by `python codegen/generate.py` from `codegen/input/{domain}` (language: {', '.join(languages)}). Do not edit.\n\n"
        + "".join(
            f"- `{l}/`: {'C# solution' if l == 'csharp' else 'Maven solution'}\n"
            for l in languages
        )
        + "- Language of each service (the `host:` of its domain in `integration/enterprise.yaml`); a service is generated only in its own language:\n"
        + per_service
        + "- `definitions/`: the YAML the hosts read at run time\n"
        + (
            "- `tests/`: scenario tests generated from `definitions/scenarios.yaml`\n"
            if any(k.startswith("tests/") for k in files)
            else ""
        )
    )
    expected = {out / rel: text for rel, text in files.items()}
    stale = []
    for folder in (
        "csharp",
        "java",
        "tests",
        "definitions",
    ):  # catalogs/, sync/ and SHA256SUMS belong to the other steps
        owned = {p: t for p, t in expected.items() if p.is_relative_to(out / folder)}
        stale += [
            f"{folder}/{s}"
            for s in write_outputs(owned, check=a.check, root=out / folder, prune=True)
        ]
    stale += write_outputs(
        {out / "README.md": files["README.md"]}, check=a.check, root=out
    )
    if not a.check:  # drop folders emptied by pruning (a language that was not chosen)
        for d in sorted((d for d in out.rglob("*") if d.is_dir()), reverse=True):
            if not any(d.iterdir()):
                d.rmdir()
    if stale:
        print(
            f"Generated {domain} project is stale: "
            + ", ".join(stale[:10])
            + (" ..." if len(stale) > 10 else ""),
            file=sys.stderr,
        )
        return 1
    print(
        f"{domain} project ({', '.join(languages)}) {'is current' if a.check else 'generated'}: {len(files)} files."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
