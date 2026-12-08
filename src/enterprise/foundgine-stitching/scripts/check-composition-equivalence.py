#!/usr/bin/env python3
"""Checks that a generated composition contract equals contracts/semantic/composition.v1.json.

  python3 check-composition-equivalence.py <generated.json> [<reference.json>]

Equal means: the same values and the same key order at every level (the checked-in file is hand-formatted, the generated
one uses the library's canonical layout, so whitespace is not compared). Standard library only.
"""
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent


def shape(node, path=""):
    """Yield (path, key order) for every object, so a reordered key is reported where it happens."""
    if isinstance(node, dict):
        yield path, list(node)
        for key, value in node.items():
            yield from shape(value, f"{path}/{key}")
    elif isinstance(node, list):
        for index, value in enumerate(node):
            yield from shape(value, f"{path}[{index}]")


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    generated = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    reference_path = pathlib.Path(sys.argv[2]) if len(sys.argv) > 2 else ROOT / "contracts/semantic/composition.v1.json"
    reference = json.loads(reference_path.read_text(encoding="utf-8"))
    if generated != reference:
        raise SystemExit(f"DIFFERENT VALUES: {sys.argv[1]} vs {reference_path}")
    if dict(shape(generated)) != dict(shape(reference)):
        raise SystemExit(f"DIFFERENT KEY ORDER: {sys.argv[1]} vs {reference_path}")
    print(f"equivalent: {sys.argv[1]}")


main()
