#!/usr/bin/env python3
"""One entry point for every generator in the repository's Customer360 federation.

    python codegen/generate.py            validate, regenerate everything, refresh codegen/snapshot/
    python codegen/generate.py --check    fail (exit 1) if anything generated, or the snapshot, is stale (what CI runs)
    python codegen/generate.py --clean    delete every generated file and keep the YAML, for a clean start (see --dry-run, --yes)

The YAML under src/federation/definitions is the only input. The generators themselves stay where the C#, Java and
Python runtimes already consume their output (src/federation/generated and the two GeneratedFederationCatalog files),
so nothing that builds against them moves. This script runs them in order and copies the result into
codegen/snapshot/, a self-contained, copy-paste-ready tree:

    snapshot/sync/      sync plan, per-service PostgreSQL migrations, Kafka topics, Debezium connectors, platform artifacts
    snapshot/catalogs/  GeneratedFederationCatalog.g.cs (C#) and GeneratedFederationCatalog.java (Java)
    snapshot/SHA256SUMS checksums of every file above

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
SYNC_OUT = ROOT / "src" / "federation" / "generated"
CATALOGS = {
    "GeneratedFederationCatalog.g.cs": ROOT / "src/federation/csharp/Foundgine.Federation/GeneratedFederationCatalog.g.cs",
    "GeneratedFederationCatalog.java": ROOT / "src/federation/java/src/main/java/com/foundgine/federation/GeneratedFederationCatalog.java",
}
DEFAULT_SNAPSHOT = ROOT / "codegen" / "snapshot"


def run(*args: str) -> None:
    print("$ python " + " ".join(args), flush=True)
    result = subprocess.run([sys.executable, *args], cwd=ROOT)
    if result.returncode != 0:
        sys.exit(result.returncode)


def norm(data: bytes) -> bytes:
    return data.replace(b"\r\n", b"\n")  # tolerate Windows checkouts


def expected_snapshot() -> dict[str, bytes]:
    """Relative path -> bytes of the snapshot as it must look for the current generator output."""
    files: dict[str, bytes] = {}
    if not SYNC_OUT.is_dir():
        sys.exit(f"missing {SYNC_OUT.relative_to(ROOT)}; run: python codegen/generate.py")
    for path in sorted(p for p in SYNC_OUT.rglob("*") if p.is_file()):
        files["sync/" + path.relative_to(SYNC_OUT).as_posix()] = norm(path.read_bytes())
    for name, path in CATALOGS.items():
        if not path.is_file():
            sys.exit(f"missing {path.relative_to(ROOT)}; run: python codegen/generate.py")
        files["catalogs/" + name] = norm(path.read_bytes())
    sums = "".join(f"{hashlib.sha256(data).hexdigest()}  {rel}\n" for rel, data in sorted(files.items()))
    files["SHA256SUMS"] = sums.encode("utf-8")
    return files


def current_snapshot(snapshot: pathlib.Path) -> dict[str, bytes]:
    if not snapshot.is_dir():
        return {}
    return {p.relative_to(snapshot).as_posix(): norm(p.read_bytes()) for p in sorted(snapshot.rglob("*")) if p.is_file()}


def export(snapshot: pathlib.Path) -> int:
    files = expected_snapshot()
    if snapshot.exists():
        shutil.rmtree(snapshot)
    for rel, data in files.items():
        target = snapshot / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    return len(files)


YAML_SUFFIXES = {".yaml", ".yml"}


def clean_targets(snapshot: pathlib.Path) -> tuple[list[pathlib.Path], list[pathlib.Path]]:
    """(files to delete, YAML files that were found inside a target and are therefore kept).

    Only the generators' own outputs are ever listed: the sync output tree, the two catalog files, the codegen snapshot
    and Python bytecode caches of the generator tools. Inputs (src/federation/definitions) are never a target, and any
    YAML that somehow sits inside a target is kept.
    """
    candidates: list[pathlib.Path] = []
    for root in (SYNC_OUT, snapshot):
        if root.is_dir():
            candidates += [f for f in root.rglob("*") if f.is_file()]
    candidates += [f for f in CATALOGS.values() if f.is_file()]
    for root in (TOOLS, ROOT / "codegen", ROOT / "src/csharp/Foundgine.Aot/python"):
        if root.is_dir():
            candidates += [f for cache in root.rglob("__pycache__") for f in cache.rglob("*") if f.is_file()]
    seen: dict[pathlib.Path, None] = dict.fromkeys(candidates)
    kept = [f for f in seen if f.suffix.lower() in YAML_SUFFIXES]
    return [f for f in seen if f not in kept], kept


def clean(snapshot: pathlib.Path, dry_run: bool, assume_yes: bool) -> None:
    files, kept = clean_targets(snapshot)
    show = lambda f: f.relative_to(ROOT).as_posix() if f.is_relative_to(ROOT) else str(f)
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
    for root in (SYNC_OUT, snapshot, *[c for c in ROOT.rglob("__pycache__") if c.is_dir()]):  # prune emptied dirs
        if root.is_dir():
            for d in sorted((d for d in root.rglob("*") if d.is_dir()), reverse=True):
                if not any(d.iterdir()):
                    d.rmdir()
            if not any(root.iterdir()):
                root.rmdir()
    print(f"ok: deleted {len(files)} generated file(s); your YAML under src/federation/definitions is untouched.")
    print("Restore the generated code any time with: python codegen/generate.py")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="verify only; write nothing; exit 1 when anything is stale")
    ap.add_argument("--snapshot-dir", type=pathlib.Path, default=DEFAULT_SNAPSHOT,
                    help="where the copy-paste-ready snapshot is written (default: codegen/snapshot)")
    ap.add_argument("--skip-validate", action="store_true", help="skip platform_check.py (the rule checks)")
    ap.add_argument("--clean", action="store_true",
                    help="delete all generated code (sync output, catalogs, snapshot) and keep the YAML")
    ap.add_argument("--dry-run", action="store_true", help="with --clean: list what would be deleted, delete nothing")
    ap.add_argument("--yes", "-y", action="store_true", help="with --clean: do not ask for confirmation")
    args = ap.parse_args()
    snapshot = args.snapshot_dir.resolve()
    if args.clean:
        if args.check:
            ap.error("--clean and --check cannot be combined")
        clean(snapshot, args.dry_run, args.yes)
        return
    if args.dry_run or args.yes:
        ap.error("--dry-run and --yes only apply with --clean")
    flag = ["--check"] if args.check else []

    if not args.skip_validate:
        run(str(TOOLS / "platform_check.py"))
    run(str(TOOLS / "generate_catalog.py"), *flag)
    run(str(TOOLS / "sync_codegen.py"), *flag)

    if args.check:
        want, have = expected_snapshot(), current_snapshot(snapshot)
        stale = sorted(k for k in want.keys() | have.keys() if want.get(k) != have.get(k))
        if stale:
            shown = stale[:10] + (["..."] if len(stale) > 10 else [])
            print(f"codegen snapshot is stale: {shown}; run: python codegen/generate.py", file=sys.stderr)
            sys.exit(1)
        print(f"ok: codegen snapshot is current ({len(want)} files)")
    else:
        count = export(snapshot)
        shown = snapshot.relative_to(ROOT) if snapshot.is_relative_to(ROOT) else snapshot
        print(f"ok: wrote {count} files to {shown}")


if __name__ == "__main__":
    main()
