#!/usr/bin/env python3
"""One entry point for every generator of the repository's federations.

    python codegen/generate.py            validate and regenerate every definition set into codegen/output/<name>/
    python codegen/generate.py --only X   only the set X (repeatable)
    python codegen/generate.py --check    fail (exit 1) if anything under codegen/output/ is stale (what CI runs)
    python codegen/generate.py --clean    delete every generated file and keep the YAML, for a clean start (see --dry-run, --yes)

Every folder codegen/definitions/<name>/ with a federation.yaml is a definition set; it is the only input of
codegen/output/<name>/:

    sync/          sync plan, per-service PostgreSQL migrations, Kafka topics, Debezium connectors
    catalogs/      csharp/GeneratedFederationCatalog.g.cs and java/com/foundgine/federation/GeneratedFederationCatalog.java
    csharp/ java/  generic code chosen by the YAML plus one folder and project per service, in the language(s) of its hosts
                   (the `language` property of codegen/generator.yaml or --language overrides them)
    definitions/   copy of the YAML the hosts read at run time
    SHA256SUMS     checksums of every file above

Only the Python standard library plus PyYAML (codegen/requirements.txt) is needed.
"""
from __future__ import annotations

import argparse
import hashlib
import pathlib
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOOLS = ROOT / "src" / "federation" / "tools"
DEFAULT_OUTPUT = ROOT / "codegen" / "output"
sys.path.insert(0, str(TOOLS))
import definition_sets  # noqa: E402


def run(*args: str) -> None:
    print("$ python " + " ".join(args), flush=True)
    result = subprocess.run([sys.executable, *args], cwd=ROOT)
    if result.returncode != 0:
        sys.exit(result.returncode)


def norm(data: bytes) -> bytes:
    return data.replace(b"\r\n", b"\n")  # tolerate Windows checkouts


def checksums(output: pathlib.Path) -> bytes:
    """SHA256SUMS content for every generated file under `output` (the file itself excluded)."""
    if not output.is_dir():
        sys.exit(f"missing {display(output)}; run: python codegen/generate.py")
    files = {p.relative_to(output).as_posix(): norm(p.read_bytes())
             for p in sorted(output.rglob("*")) if p.is_file() and p.name != "SHA256SUMS" and "__pycache__" not in p.parts}
    return "".join(f"{hashlib.sha256(data).hexdigest()}  {rel}\n" for rel, data in sorted(files.items())).encode("utf-8")


def display(path: pathlib.Path) -> str:
    return path.relative_to(ROOT).as_posix() if path.is_relative_to(ROOT) else str(path)


YAML_SUFFIXES = {".yaml", ".yml"}


def clean_targets(output: pathlib.Path) -> tuple[list[pathlib.Path], list[pathlib.Path]]:
    """(files to delete, YAML files that were found inside a target and are therefore kept).

    Only the generators' own outputs are ever listed: the output tree and Python bytecode caches of the generator
    tools. Inputs (codegen/definitions) are never a target, and any YAML that somehow sits inside a target is kept.
    """
    candidates: list[pathlib.Path] = []
    if output.is_dir():
        candidates += [f for f in output.rglob("*") if f.is_file()]
    for root in (TOOLS, ROOT / "codegen"):
        if root.is_dir():
            candidates += [f for cache in root.rglob("__pycache__") for f in cache.rglob("*") if f.is_file()]
    apps_output = ROOT / "codegen" / "apps-output"
    if output == DEFAULT_OUTPUT and apps_output.is_dir():
        candidates += [f for f in apps_output.rglob("*") if f.is_file()]
    seen: dict[pathlib.Path, None] = dict.fromkeys(candidates)
    kept = [f for f in seen if f.suffix.lower() in YAML_SUFFIXES]
    return [f for f in seen if f not in kept], kept


def clean(output: pathlib.Path, dry_run: bool, assume_yes: bool) -> None:
    files, kept = clean_targets(output)
    show = display
    if not files:
        print("nothing to clean: no generated files found")
        return
    print(f"{len(files)} generated file(s) will be deleted; YAML definitions are never touched:")
    for f in files[:12]:
        print("  - " + show(f))
    if len(files) > 12:
        print(f"  ... and {len(files) - 12} more")
    for f in kept:
        print("  (kept YAML) " + show(f))
    if dry_run:
        print("dry run: nothing was deleted")
        return
    if not assume_yes:
        if not sys.stdin.isatty():
            sys.exit("refusing to delete without confirmation; rerun with --yes (or --dry-run to preview)")
        if input("Delete these files? [y/N] ").strip().lower() not in {"y", "yes"}:
            sys.exit("aborted; nothing was deleted")
    for f in files:
        f.unlink()
    for root in (output, *[c for c in ROOT.rglob("__pycache__") if c.is_dir()]):  # prune emptied dirs
        if root.is_dir():
            for d in sorted((d for d in root.rglob("*") if d.is_dir()), reverse=True):
                if not any(d.iterdir()):
                    d.rmdir()
            if not any(root.iterdir()):
                root.rmdir()
    print(f"ok: deleted {len(files)} generated file(s); your YAML under codegen/definitions is untouched.")
    print("Restore the generated code any time with: python codegen/generate.py")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="verify only; write nothing; exit 1 when anything is stale")
    ap.add_argument("--only", action="append", metavar="NAME", help="generate only this definition set (repeatable)")
    ap.add_argument("--output-dir", type=pathlib.Path, default=DEFAULT_OUTPUT,
                    help="where the generated code is written (default: codegen/output, next to this script; one folder per set)")
    ap.add_argument("--language", choices=["csharp", "java", "both", "ask"],
                    help="language of the generated project; overrides `language` in codegen/generator.yaml (csharp, java, both or ask)")
    ap.add_argument("--skip-validate", action="store_true", help="skip platform_check.py (the rule checks)")
    ap.add_argument("--clean", action="store_true", help="delete all generated code and keep the YAML")
    ap.add_argument("--dry-run", action="store_true", help="with --clean: list what would be deleted, delete nothing")
    ap.add_argument("--yes", "-y", action="store_true", help="with --clean: do not ask for confirmation")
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
        sets = definition_sets.discover()
    except definition_sets.DefinitionSetError as error:
        apps = ROOT / "codegen" / "apps"
        if args.only or output != DEFAULT_OUTPUT or not any(apps.glob("*/definitions")):
            sys.exit(str(error))
        # No federation sets, but applications from the app generator: generate those.
        run("codegen/generate_contracts.py", *(["--check"] if args.check else []))
        return
    selected = sets
    if args.only:
        unknown = sorted(set(args.only) - {s.name for s in sets})
        if unknown:
            ap.error(f"unknown definition set(s): {', '.join(unknown)}; found: {', '.join(s.name for s in sets)}")
        selected = [s for s in sets if s.name in args.only]

    # Applications (codegen/apps/<name>/definitions, from the app generator): YAML -> typed C#/Java for every contract kind.
    if not args.only and output == DEFAULT_OUTPUT:
        run("codegen/generate_contracts.py", *(["--check"] if args.check else []))

    for definitions in selected:
        print(f"== {definitions.name}", flush=True)
        generate(definitions, output / definitions.name, args)

    # an output folder whose definition set was removed or renamed is stale (only for the repository's own output tree)
    if output == DEFAULT_OUTPUT and output.is_dir():
        orphans = sorted(p.name for p in output.iterdir() if p.is_dir() and p.name not in {s.name for s in sets})
        if orphans:
            print(f"{display(output)} has output without a definition set: {', '.join(orphans)}", file=sys.stderr)
            if args.check:
                sys.exit(1)
            print("delete it, or restore codegen/definitions/<name>/", file=sys.stderr)


def generate(definitions: pathlib.Path, output: pathlib.Path, args: argparse.Namespace) -> None:
    flag = ["--check"] if args.check else []
    select = ["--definitions", str(definitions)]
    if not args.skip_validate:
        run(str(TOOLS / "platform_check.py"), *select)
    run(str(TOOLS / "generate_catalog.py"), *select, "--out", str(output / "catalogs"), *flag)
    run(str(TOOLS / "sync_codegen.py"), *select, "--out", str(output / "sync"), *flag)
    lang = ["--language", args.language] if args.language else []
    run(str(TOOLS / "generate_project.py"), *select, "--out", str(output), "--catalogs", str(output / "catalogs"), *lang, *flag)
    run(str(TOOLS / "generate_run.py"), *select, "--out", str(output), *flag)

    sums_path = output / "SHA256SUMS"
    if args.check:
        have = norm(sums_path.read_bytes()) if sums_path.is_file() else b""
        if checksums(output) != have:
            print(f"{display(output)} checksums are stale; run: python codegen/generate.py", file=sys.stderr)
            sys.exit(1)
        print(f"ok: {display(output)} is current")
    else:
        sums_path.write_bytes(checksums(output))
        print(f"ok: wrote {display(output)}")


if __name__ == "__main__":
    main()
