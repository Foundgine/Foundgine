#!/usr/bin/env python3
"""One entry point for every generator of the repository: every sample is generated into codegen/output/<name>/.

    python codegen/generate.py            validate and regenerate every sample into codegen/output/<name>/
    python codegen/generate.py --only X   only the sample X (repeatable)
    python codegen/generate.py --list     list the samples found, with their kind, and exit
    python codegen/generate.py --check    fail (exit 1) if anything under codegen/output/ is stale (what CI runs)
    python codegen/generate.py --clean    delete every generated file and keep the YAML, for a clean start (see --dry-run, --yes)

A sample is a folder codegen/input/<name>/ (shipped) or codegen/input/<name>/ (yours; wins on the same name),
always shaped the same way: codegen.yaml, definitions/ (the input YAML), optionally reference/ and README.md.
What it generates follows from its definitions (see codegen/foundgine_codegen/discovery.py):

    federation   definitions/federation.yaml present
                 sync/          sync plan, per-service PostgreSQL migrations, Kafka topics, Debezium connectors
                 catalogs/      csharp/GeneratedFederationCatalog.g.cs and java/com/foundgine/federation/GeneratedFederationCatalog.java
                 csharp/ java/  generic code chosen by the YAML plus one folder and project per service, in the language(s) of its hosts
                                (the `language` property of codegen/generator.yaml or --language overrides them)
                 definitions/   copy of the YAML the hosts read at run time
    contracts    everything else; codegen.yaml may also declare `generators` (the sample's own scripts) and `hooks`
                 csharp/ java/  typed contract types, catalog, model entities, evidence input/output types
                 platform/      the platform compiler's manifests

Both kinds end with SHA256SUMS, the checksums of every file of the sample's output folder.

Only the Python standard library plus PyYAML (codegen/requirements.txt) is needed.
"""

from __future__ import annotations

import argparse
import pathlib
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOOLS = ROOT / "src" / "federation" / "tools"
CODEGEN = ROOT / "codegen"
sys.path.insert(0, str(CODEGEN))
from foundgine_codegen import discovery, sums  # noqa: E402

DEFAULT_OUTPUT = discovery.OUTPUT_DIR


def run(*args: str) -> None:
    print("$ python " + " ".join(args), flush=True)
    result = subprocess.run([sys.executable, *args], cwd=ROOT)
    if result.returncode != 0:
        sys.exit(result.returncode)


def checksums(output: pathlib.Path) -> bytes:
    """SHA256SUMS content for every generated file under `output` (the file itself excluded)."""
    if not output.is_dir():
        sys.exit(f"missing {display(output)}; run: python codegen/generate.py")
    files = {
        p.relative_to(output).as_posix(): p.read_bytes()
        for p in sorted(output.rglob("*"))
        if p.is_file() and "__pycache__" not in p.parts
    }
    return sums.sums(files)


def display(path: pathlib.Path) -> str:
    return path.relative_to(ROOT).as_posix() if path.is_relative_to(ROOT) else str(path)


YAML_SUFFIXES = {".yaml", ".yml"}


def clean_targets(
    output: pathlib.Path,
) -> tuple[list[pathlib.Path], list[pathlib.Path]]:
    """(files to delete, YAML files that were found inside a target and are therefore kept).

    Only the generators' own outputs are ever listed: the output tree and Python bytecode caches of the generator
    tools. Inputs (codegen/input, codegen/input) are never a target, and any YAML that somehow sits inside a
    target is kept.
    """
    candidates: list[pathlib.Path] = []
    if output.is_dir():
        candidates += [f for f in output.rglob("*") if f.is_file()]
    for root in (TOOLS, CODEGEN):
        if root.is_dir():
            candidates += [
                f
                for cache in root.rglob("__pycache__")
                for f in cache.rglob("*")
                if f.is_file()
            ]
    seen: dict[pathlib.Path, None] = dict.fromkeys(candidates)
    kept = [f for f in seen if f.suffix.lower() in YAML_SUFFIXES]
    return [f for f in seen if f not in kept], kept


def clean(output: pathlib.Path, dry_run: bool, assume_yes: bool) -> None:
    files, kept = clean_targets(output)
    if not files:
        print("nothing to clean: no generated files found")
        return
    print(
        f"{len(files)} generated file(s) will be deleted; YAML definitions are never touched:"
    )
    for f in files[:12]:
        print("  - " + display(f))
    if len(files) > 12:
        print(f"  ... and {len(files) - 12} more")
    for f in kept:
        print("  (kept YAML) " + display(f))
    if dry_run:
        print("dry run: nothing was deleted")
        return
    if not assume_yes:
        if not sys.stdin.isatty():
            sys.exit(
                "refusing to delete without confirmation; rerun with --yes (or --dry-run to preview)"
            )
        if input("Delete these files? [y/N] ").strip().lower() not in {"y", "yes"}:
            sys.exit("aborted; nothing was deleted")
    for f in files:
        f.unlink()
    for root in (
        output,
        *[c for c in ROOT.rglob("__pycache__") if c.is_dir()],
    ):  # prune emptied dirs
        if root.is_dir():
            for d in sorted((d for d in root.rglob("*") if d.is_dir()), reverse=True):
                if not any(d.iterdir()):
                    d.rmdir()
            if not any(root.iterdir()):
                root.rmdir()
    print(
        f"ok: deleted {len(files)} generated file(s); your YAML under codegen/input and codegen/input is untouched."
    )
    print("Restore the generated code any time with: python codegen/generate.py")


def select(
    samples: list[discovery.Sample], only: list[str] | None
) -> list[discovery.Sample]:
    if not only:
        return samples
    unknown = sorted(set(only) - {s.name for s in samples})
    if unknown:
        sys.exit(
            f"unknown sample(s): {', '.join(unknown)}; found: {', '.join(s.name for s in samples)}"
        )
    return [s for s in samples if s.name in only]


def main() -> None:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument(
        "--check",
        action="store_true",
        help="verify only; write nothing; exit 1 when anything is stale",
    )
    ap.add_argument(
        "--only",
        action="append",
        metavar="NAME",
        help="generate only this sample (repeatable)",
    )
    ap.add_argument(
        "--list", action="store_true", help="list the samples found and exit"
    )
    ap.add_argument(
        "--output-dir",
        type=pathlib.Path,
        default=DEFAULT_OUTPUT,
        help="where the generated code is written (default: codegen/output, next to this script; one folder per sample)",
    )
    ap.add_argument(
        "--language",
        choices=["csharp", "java", "both", "ask"],
        help="language of federation samples; overrides `language` in codegen/generator.yaml (csharp, java, both or ask)",
    )
    ap.add_argument(
        "--skip-validate",
        action="store_true",
        help="skip platform_check.py (the rule checks of federation samples)",
    )
    ap.add_argument(
        "--clean",
        action="store_true",
        help="delete all generated code and keep the YAML",
    )
    ap.add_argument(
        "--dry-run",
        action="store_true",
        help="with --clean: list what would be deleted, delete nothing",
    )
    ap.add_argument(
        "--yes",
        "-y",
        action="store_true",
        help="with --clean: do not ask for confirmation",
    )
    args = ap.parse_args()
    output = args.output_dir.resolve()
    if args.clean:
        if args.check:
            ap.error("--clean and --check cannot be combined")
        clean(output, args.dry_run, args.yes)
        return
    if args.dry_run or args.yes:
        ap.error("--dry-run and --yes only apply with --clean")

    try:
        samples = discovery.discover()
        federation = discovery.discover(kind=discovery.FEDERATION, required=False)
        if federation:
            sys.path.insert(0, str(TOOLS))
            import definition_sets  # noqa: PLC0415  (its port/topic/secret check spans every federation sample)

            definition_sets.discover()
    except discovery.DiscoveryError as error:
        sys.exit(str(error))

    if args.list:
        width = max(len(s.name) for s in samples)
        for s in samples:
            print(
                f"{s.name:<{width}}  {s.kind:<10}  {display(s.path)}  ->  {display(DEFAULT_OUTPUT / s.name)}"
            )
        return

    for sample in select(samples, args.only):
        print(f"== {sample.name} ({sample.kind})", flush=True)
        if sample.kind == discovery.FEDERATION:
            generate_federation(sample, output / sample.name, args)
        else:
            generate_contracts(sample, output, args)

    # an output folder whose sample was removed or renamed is stale (only for the repository's own output tree)
    if output == DEFAULT_OUTPUT and output.is_dir():
        orphans = sorted(
            p.name
            for p in output.iterdir()
            if p.is_dir()
            and p.name not in {s.name for s in samples}
            and discovery.has_files(p)
        )
        if orphans:
            print(
                f"{display(output)} has output without a sample: {', '.join(orphans)}",
                file=sys.stderr,
            )
            if args.check:
                sys.exit(1)
            print(
                "delete it, or restore codegen/input/<name>/ or codegen/input/<name>/",
                file=sys.stderr,
            )


def generate_contracts(
    sample: discovery.Sample, output: pathlib.Path, args: argparse.Namespace
) -> None:
    run(
        "codegen/generate_contracts.py",
        "--only",
        sample.name,
        "--output-dir",
        str(output),
        *(["--check"] if args.check else []),
    )
    check = ["--check"] if args.check else []
    for script in sample.generators:
        run(display(sample.path / script), *check)
    if sample.hooks:
        run("codegen/generate_hooks.py", "--sample", sample.name, *check)


def generate_federation(
    sample: discovery.Sample, output: pathlib.Path, args: argparse.Namespace
) -> None:
    flag = ["--check"] if args.check else []
    select_set = ["--definitions", str(sample.definitions)]
    if not args.skip_validate:
        run(str(TOOLS / "platform_check.py"), *select_set)
    run(
        str(TOOLS / "generate_catalog.py"),
        *select_set,
        "--out",
        str(output / "catalogs"),
        *flag,
    )
    run(
        str(TOOLS / "sync_codegen.py"),
        *select_set,
        "--out",
        str(output / "sync"),
        *flag,
    )
    lang = ["--language", args.language] if args.language else []
    run(
        str(TOOLS / "generate_project.py"),
        *select_set,
        "--out",
        str(output),
        "--catalogs",
        str(output / "catalogs"),
        *lang,
        *flag,
    )
    run(str(TOOLS / "generate_run.py"), *select_set, "--out", str(output), *flag)

    sums_path = output / sums.NAME
    if args.check:
        have = sums.norm(sums_path.read_bytes()) if sums_path.is_file() else b""
        if checksums(output) != have:
            print(
                f"{display(output)} checksums are stale; run: python codegen/generate.py",
                file=sys.stderr,
            )
            sys.exit(1)
        print(f"ok: {display(output)} is current")
    else:
        sums_path.write_bytes(checksums(output))
        print(f"ok: wrote {display(output)}")


if __name__ == "__main__":
    main()
