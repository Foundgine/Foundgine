"""Golden canonical IR. Regenerate deliberately with: FOUNDGINE_UPDATE_GOLDEN=1 python -m unittest discover -s codegen/tests"""

from __future__ import annotations

import json
import os
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "codegen"))

from foundgine_aot import CanonicalIrError, build_ir, canonical_json, snake_case  # noqa: E402
from foundgine_codegen.contract import (
    fingerprint,
    load_with_includes,
    normalize,
    semantic_errors,
)  # noqa: E402

CONFORMANCE = ROOT / "src/conformance/configuration"
CASES = json.loads((CONFORMANCE / "ir/cases.json").read_text(encoding="utf-8"))["cases"]


def compile_ir(path: pathlib.Path) -> str:
    document = load_with_includes(path)
    errors = semantic_errors(document)
    if errors:
        raise AssertionError(errors)
    return canonical_json(build_ir(normalize(document), fingerprint(document))) + "\n"


@unittest.skipUnless(
    (CONFORMANCE / "ir/cases.json").is_file(),
    "conformance fixtures are not part of a copied generator",
)
class CanonicalIrTests(unittest.TestCase):
    def test_golden(self) -> None:
        for case in CASES:
            with self.subTest(case["name"]):
                actual = compile_ir((CONFORMANCE / case["source"]).resolve())
                golden = CONFORMANCE / "ir" / f"{case['name']}.ir.json"
                if os.environ.get("FOUNDGINE_UPDATE_GOLDEN"):
                    golden.write_text(actual, encoding="utf-8", newline="\n")
                self.assertEqual(golden.read_text(encoding="utf-8"), actual)

    def test_only_schema_version_1(self) -> None:
        with self.assertRaises(CanonicalIrError):
            build_ir({"schemaVersion": 3, "models": []}, "x")

    def test_snake_case(self) -> None:
        self.assertEqual(
            ["customer_number", "http_url", "id", "as_of2_date"],
            [snake_case(x) for x in ("CustomerNumber", "HTTPUrl", "Id", "AsOf2Date")],
        )


if __name__ == "__main__":
    unittest.main()
