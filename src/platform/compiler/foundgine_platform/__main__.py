"""CLI: python -m foundgine_platform compile INPUT... [--v1 FILE...] --out DIR [--check]"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from .compiler import compile_platform


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="foundgine_platform")
    sub = parser.add_subparsers(dest="command", required=True)
    compile_cmd = sub.add_parser("compile", help="compile contracts into canonical artifacts")
    compile_cmd.add_argument("inputs", nargs="+", type=Path)
    compile_cmd.add_argument("--v1", nargs="*", default=[], type=Path, help="YAML v1 configurations to import models from")
    compile_cmd.add_argument("--v1-bind", nargs="*", default=[], type=Path, dest="v1_bind",
                             help="YAML v1 configurations whose db integrations are imported as well as their models")
    compile_cmd.add_argument("--out", type=Path, required=True)
    compile_cmd.add_argument("--check", action="store_true", help="fail if --out differs from a fresh compile")
    args = parser.parse_args(argv)

    result = compile_platform(args.inputs, v1_configs=args.v1, v1_bound_configs=args.v1_bind)
    for diagnostic in result.diagnostics.sorted():
        print(diagnostic, file=sys.stderr)
    if not result.ok:
        print(f"failed: {len(result.diagnostics.errors)} error(s)", file=sys.stderr)
        return 1
    rendered = result.render()
    if args.check:
        stale = [p for p, data in rendered.items() if not (args.out / p).is_file() or (args.out / p).read_bytes() != data]
        extra = [p.relative_to(args.out).as_posix() for p in args.out.rglob("*.json")
                 if p.relative_to(args.out).as_posix() not in rendered] if args.out.is_dir() else []
        if stale or extra:
            print(f"stale artifacts: {sorted(stale + extra)}; run src/platform/run.sh --regenerate", file=sys.stderr)
            return 1
    else:
        for relative, data in rendered.items():
            target = args.out / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
    print(f"ok: {len(rendered)} artifacts, fingerprint {result.artifacts['manifest.v1.json']['fingerprint']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
