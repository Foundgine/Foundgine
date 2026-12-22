"""CLI: python -m foundgine_platform compile INPUT... [--v1 FILE...] --out DIR [--check]"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from .compiler import compile_platform


def _check_artifacts(out: Path, rendered: dict[str, bytes]) -> int:
    """Return zero when output exactly matches freshly compiled artifacts."""
    if not out.is_dir():
        print(f"stale artifacts: output directory does not exist: {out}", file=sys.stderr)
        return 1

    stale = [
        relative
        for relative, data in rendered.items()
        if not (out / relative).is_file()
        or (out / relative).read_bytes() != data
    ]

    expected = set(rendered)
    extra = [
        path.relative_to(out).as_posix()
        for path in out.rglob("*.json")
        if path.relative_to(out).as_posix() not in expected
    ]

    if stale or extra:
        differences = sorted(set(stale + extra))
        print(
            f"stale artifacts: {differences}; "
            "run src/platform/run.sh --regenerate",
            file=sys.stderr,
        )
        return 1

    return 0


def _write_artifacts(out: Path, rendered: dict[str, bytes]) -> int:
    """Write freshly compiled artifacts."""
    try:
        out.mkdir(parents=True, exist_ok=True)

        for relative, data in sorted(rendered.items()):
            target = out / relative

            # Prevent generated paths escaping the output directory.
            if not target.resolve().is_relative_to(out.resolve()):
                print(
                    f"invalid artifact path: {relative}",
                    file=sys.stderr,
                )
                return 1

            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)

    except OSError as exc:
        print(f"artifact write failed: {exc}", file=sys.stderr)
        return 1

    return 0


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="foundgine_platform")
    sub = parser.add_subparsers(dest="command", required=True)

    compile_cmd = sub.add_parser(
        "compile",
        help="compile contracts into canonical artifacts",
    )

    compile_cmd.add_argument(
        "inputs",
        nargs="+",
        type=Path,
    )

    compile_cmd.add_argument(
        "--v1",
        nargs="*",
        default=[],
        type=Path,
        help="YAML v1 configurations to import models from",
    )

    compile_cmd.add_argument(
        "--v1-bind",
        nargs="*",
        default=[],
        type=Path,
        dest="v1_bind",
        help="YAML v1 configurations whose db integrations are imported as well as their models",
    )

    compile_cmd.add_argument(
        "--out",
        type=Path,
        required=True,
    )

    compile_cmd.add_argument(
        "--check",
        action="store_true",
        help="fail if --out differs from a fresh compile",
    )

    args = parser.parse_args(argv)

    try:
        result = compile_platform(
            args.inputs,
            v1_configs=args.v1,
            v1_bound_configs=args.v1_bind,
        )
    except (OSError, ValueError) as exc:
        print(f"compilation failed: {exc}", file=sys.stderr)
        return 1

    for diagnostic in result.diagnostics.sorted():
        print(diagnostic, file=sys.stderr)

    if not result.ok:
        print(
            f"failed: {len(result.diagnostics.errors)} error(s)",
            file=sys.stderr,
        )
        return 1

    rendered = result.render()

    if args.check:
        if _check_artifacts(args.out, rendered) != 0:
            return 1
    else:
        if _write_artifacts(args.out, rendered) != 0:
            return 1

    fingerprint = result.artifacts["manifest.v1.json"]["fingerprint"]

    print(
        f"ok: {len(rendered)} artifacts, fingerprint {fingerprint}"
    )

    return 0


if __name__ == "__main__":
    sys.exit(main())