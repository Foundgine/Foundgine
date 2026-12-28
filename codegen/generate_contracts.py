#!/usr/bin/env python3
"""YAML is the source: generate typed C#/Java (and the platform artifacts) for every contract sample.

    python codegen/generate_contracts.py                 every contract sample into codegen/output/<name>/
    python codegen/generate_contracts.py --only Name     only that sample (repeatable)
    python codegen/generate_contracts.py --output-dir DIR   write DIR/<name>/ instead of codegen/output/<name>/
    python codegen/generate_contracts.py --check         write nothing; exit 1 when output or schemas are stale
    python codegen/generate_contracts.py --definitions DIR --name Shop --out DIR     any definitions folder, once

A contract sample is any codegen/input/<name>/ or codegen/input/<name>/ without a federation.yaml (see
foundgine_codegen/discovery.py). `python codegen/generate.py` does this for them and the federation samples together.
"""

from __future__ import annotations

import argparse
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from foundgine_codegen import contract_sample, contract_tests, discovery  # noqa: E402
from foundgine_codegen import contracts_gen as gen  # noqa: E402


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument("--check", action="store_true")
    ap.add_argument(
        "--init-tests",
        action="store_true",
        help="write definitions/Scenarios.ymal where a sample has none",
    )
    ap.add_argument("--only", action="append", metavar="NAME")
    ap.add_argument("--definitions", type=pathlib.Path)
    ap.add_argument("--name")
    ap.add_argument("--out", type=pathlib.Path)
    ap.add_argument(
        "--output-dir",
        type=pathlib.Path,
        help="where the samples are written, one folder per sample (default: codegen/output)",
    )
    ap.add_argument(
        "--v1",
        nargs="*",
        default=[],
        type=pathlib.Path,
        help="with --definitions: v1 files to import models from",
    )
    ap.add_argument(
        "--v1-bind",
        nargs="*",
        default=[],
        type=pathlib.Path,
        help="with --definitions: v1 files whose models and db integrations are imported",
    )
    a = ap.parse_args(argv)

    if a.check:
        drift = gen.schema_drift()
        if drift:
            print(
                f"codegen/schemas differs from src/platform/contracts/schemas: {drift}",
                file=sys.stderr,
            )
            return 1
    else:
        gen.sync_schemas()

    if a.out and not a.definitions:
        ap.error(
            "--out only applies with --definitions; samples are written to codegen/output/<name>/ (see --output-dir)"
        )
    if a.output_dir and a.definitions:
        ap.error("--output-dir and --definitions cannot be combined; use --out")
    if a.init_tests:
        if a.check or a.definitions:
            ap.error(
                "--init-tests works on samples and cannot be combined with --check or --definitions"
            )
        for sample in discovery.discover(kind=discovery.CONTRACTS, required=False):
            target = sample.definitions / contract_tests.FILE
            if (a.only and sample.name not in a.only) or target.exists():
                continue
            result, platform = gen.compile_definitions(
                sample.definitions, sample.v1_model_paths, sample.root_paths
            )
            text = contract_tests.scaffold(gen.select_contracts(result, platform))
            target.write_text(text, encoding="utf-8", newline="\n")
            print(f"{sample.name}: wrote {target}")
        return 0
    failed = False
    if a.definitions:
        if not a.out:
            ap.error("--definitions requires --out")
        name = a.name or a.definitions.resolve().parent.name
        try:
            files = gen.generate(a.definitions.resolve(), name, a.v1, a.v1_bind)
        except (gen.GenerationError, ValueError) as error:
            print(f"{name}: {error}", file=sys.stderr)
            return 1
        jobs = [(name, a.out.resolve(), files)]
    else:
        try:
            samples = discovery.discover(kind=discovery.CONTRACTS, required=False)
        except discovery.DiscoveryError as error:
            print(error, file=sys.stderr)
            return 1
        unknown = set(a.only or []) - {s.name for s in samples}
        if unknown:
            ap.error(
                f"unknown contract sample(s): {sorted(unknown)}; found: {[s.name for s in samples]}"
            )
        jobs = []
        for sample in samples:
            if a.only and sample.name not in a.only:
                continue
            try:
                jobs.append(
                    (
                        sample.name,
                        (a.output_dir.resolve() / sample.name)
                        if a.output_dir
                        else sample.output,
                        contract_sample.files(sample),
                    )
                )
            except (gen.GenerationError, ValueError) as error:
                print(f"{sample.name}: {error}", file=sys.stderr)
                return 1

    for name, output, files in jobs:
        if a.check:
            differences = contract_sample.stale(output, files)
            if differences:
                failed = True
                print(
                    f"{name}: stale generated files: {differences[:8]}; run python codegen/generate_contracts.py",
                    file=sys.stderr,
                )
            else:
                print(f"{name}: current ({len(files)} files)")
        else:
            try:
                contract_sample.write(output, files)
            except gen.GenerationError as error:
                print(f"{name}: {error}", file=sys.stderr)
                return 1
            print(f"{name}: generated {len(files)} files in {output}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
