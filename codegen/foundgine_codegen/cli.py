"""The ``foundgine-codegen`` command (also ``python -m foundgine_codegen``)."""

from __future__ import annotations

import argparse
import pathlib
import sys

from . import contract_sample, contracts_gen as gen
from .solution import SolutionError, generate_solution, read_setup

USAGE = """usage: foundgine-codegen <command> [options]

  solution   --from SETUP --out DIR           the whole solution from an app generator .zip (or folder)
  contracts  --definitions DIR --name NAME --out DIR [--check]
                                              only the typed C#/Java contracts and platform manifests
  init       [--path DIR --lang L --yes ...]  create a workspace (foundgine.yaml and definitions/)
  generate   [--path DIR --yes ...]           create or update the workspace's .NET projects
  version
"""


def _solution(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(prog="foundgine-codegen solution")
    ap.add_argument(
        "--from",
        dest="source",
        required=True,
        help="app generator .zip, or a folder with foundgine.yaml",
    )
    ap.add_argument(
        "--out", required=True, type=pathlib.Path, help="an empty or new folder"
    )
    a = ap.parse_args(argv)
    solution = generate_solution(read_setup(a.source))
    solution.write(a.out)
    print(
        f"{solution.app} ({', '.join(solution.languages)}): wrote {len(solution.files)} files to {a.out}"
    )
    for note in solution.notes:
        print(f"note: {note}")
    return 0


def _contracts(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(prog="foundgine-codegen contracts")
    ap.add_argument("--definitions", required=True, type=pathlib.Path)
    ap.add_argument("--name", required=True)
    ap.add_argument("--out", required=True, type=pathlib.Path)
    ap.add_argument(
        "--check", action="store_true", help="write nothing; exit 1 when --out is stale"
    )
    a = ap.parse_args(argv)
    files = gen.generate(a.definitions.resolve(), a.name)
    files[contract_sample.SUMS] = contract_sample.sums(files)
    if a.check:
        different = contract_sample.stale(a.out, files)
        print(
            f"stale: {different[:8]}" if different else f"current ({len(files)} files)"
        )
        return 1 if different else 0
    contract_sample.write(a.out, files)
    print(f"{a.name}: generated {len(files)} files in {a.out}")
    return 0


def main(argv: list[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    if not argv or argv[0] in ("-h", "--help", "help"):
        print(USAGE, end="")
        return 0 if argv else 2
    command, rest = argv[0], argv[1:]
    try:
        if command == "solution":
            return _solution(rest)
        if command == "contracts":
            return _contracts(rest)
        if command == "init":
            from .solution import foundgine_init

            return foundgine_init.main(rest)
        if command == "generate":
            try:
                from .scaffold import foundgine_generate
            except ImportError:
                import foundgine_generate
            return foundgine_generate.main(rest)
        if command in ("version", "--version"):
            from importlib.metadata import PackageNotFoundError, version

            try:
                print(version("foundgine-codegen"))
            except PackageNotFoundError:
                from .solution import foundgine_init

                print(foundgine_init.FOUNDGINE_VERSION)
            return 0
    except (SolutionError, gen.GenerationError, ValueError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(f"unknown command: {command}\n{USAGE}", file=sys.stderr, end="")
    return 2


if __name__ == "__main__":
    sys.exit(main())
