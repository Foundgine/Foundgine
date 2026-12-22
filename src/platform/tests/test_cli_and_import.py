"""CLI behaviour, YAML v1 model import and executor edge cases."""
import contextlib
import io
import tempfile
import unittest
import sys
from pathlib import Path

# Make shared test helpers importable on Windows and Linux.
TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from support import EXAMPLES, PRODUCT_MODEL, V1_CUSTOMER, compile_with, integration

from foundgine_platform.__main__ import main
from foundgine_platform.grounding_runtime import GroundingContext, execute

TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

def run_cli(*args):
    out, err = io.StringIO(), io.StringIO()

    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = main(list(map(str, args)))

    return code, out.getvalue(), err.getvalue()


class Cli(unittest.TestCase):
    def test_compile_then_check_then_detect_tampering(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = [
                "compile",
                EXAMPLES,
                "--v1",
                V1_CUSTOMER,
                "--out",
                tmp,
            ]

            # Initial compilation.
            code, out, err = run_cli(*base)

            self.assertEqual(
                code,
                0,
                f"CLI compilation failed.\n"
                f"STDOUT:\n{out}\n"
                f"STDERR:\n{err}",
            )

            self.assertRegex(
                out,
                r"^ok: \d+ artifacts, fingerprint ",
            )

            # Checking freshly generated artifacts must succeed.
            code, out, err = run_cli(*base, "--check")

            self.assertEqual(
                code,
                0,
                f"CLI artifact check failed.\n"
                f"STDOUT:\n{out}\n"
                f"STDERR:\n{err}",
            )

            # Tampering with a generated artifact must be detected.
            target = Path(tmp, "grounding", "query-plans.v1.json")

            self.assertTrue(
                target.is_file(),
                f"Expected generated artifact missing: {target}",
            )

            target.write_text(
                target.read_text(encoding="utf-8") + " ",
                encoding="utf-8",
            )

            code, out, err = run_cli(*base, "--check")

            self.assertEqual(code, 1)
            self.assertIn("stale artifacts", err)
            self.assertIn("query-plans.v1.json", err)

            # Additional JSON files must also be detected.
            stray = Path(tmp, "stray.json")
            stray.write_text("{}", encoding="utf-8")

            code, out, err = run_cli(*base, "--check")

            self.assertEqual(code, 1)
            self.assertIn("stale artifacts", err)
            self.assertIn("stray.json", err)

    def test_invalid_contracts_fail_with_diagnostics(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as out:
            Path(src, "bad.yaml").write_text(
                PRODUCT_MODEL.replace(
                    "identity: [Id]",
                    "identity: [Id]\n  colour: red",
                ),
                encoding="utf-8",
            )

            code, stdout, err = run_cli(
                "compile",
                src,
                "--out",
                out,
            )

            self.assertEqual(
                code,
                1,
                f"Invalid contract unexpectedly compiled.\n"
                f"STDOUT:\n{stdout}\n"
                f"STDERR:\n{err}",
            )

            self.assertIn("SCHEMA_VIOLATION", err)

            # Failed compilation must not produce partial artifacts.
            self.assertFalse(
                any(Path(out).iterdir()),
                "Failed compilation unexpectedly wrote artifacts.",
            )


class V1Import(unittest.TestCase):
    def test_models_are_imported_with_both_identities(self):
        result = compile_with(v1=True)

        self.assertTrue(
            result.ok,
            result.diagnostics.sorted(),
        )

        models = result.registries.models

        for key in (
            "Customer@v1",
            "Example.Integration.Customer@v1",
            "Order@v1",
            "Example.Integration.Order@v1",
        ):
            self.assertIn(key, models)

        email = next(
            p for p in models["Customer@v1"].spec["properties"]
            if p["name"] == "Email"
        )

        self.assertTrue(email["nullable"] and not email["required"])
        self.assertEqual("personal", email["classification"])

        self.assertEqual(
            "src/conformance/configuration/valid/customer-integration.yaml",
            models["Customer@v1"].source,
        )

    def test_missing_v1_file_is_a_clean_error(self):
        from foundgine_platform.compiler import compile_platform

        with tempfile.TemporaryDirectory() as tmp:
            bad = Path(tmp, "broken.yaml")
            bad.write_text(
                "models: [unclosed\n",
                encoding="utf-8",
            )

            result = compile_platform(
                [],
                v1_configs=[bad],
            )

            self.assertIn(
                "YAML_INVALID",
                result.diagnostics.error_codes(),
            )

    def test_unmapped_nullable_property_is_allowed_but_required_is_not(self):
        ok = integration(
            model="Example.Integration.Customer@v1",
            propertyMappings={
                "Id": "i",
                "Name": "n",
            },
        )

        result = compile_with(ok, v1=True)

        self.assertTrue(
            result.ok,
            result.diagnostics.sorted(),
        )

        bad = integration(
            model="Example.Integration.Customer@v1",
            propertyMappings={
                "Id": "i",
            },
        )

        result = compile_with(bad, v1=True)

        self.assertIn(
            "MAPPING_REQUIRED_UNMAPPED",
            result.diagnostics.error_codes(),
        )


PLAN = [
    {
        "order": 0,
        "step": "authorize",
        "requiredClaims": [],
        "tenantScoped": True,
        "enforceSourcePermissions": True,
    },
    {
        "order": 1,
        "step": "retrieve",
        "strategy": "lexical",
        "source": "a",
        "adapter": "x",
        "capability": "c",
        "provider": "p",
        "topK": 2,
    },
    {
        "order": 2,
        "step": "normalize",
        "scoreNormalization": "none",
    },
    {
        "order": 3,
        "step": "rank",
        "algorithm": "provider_relevance",
        "topK": 10,
    },
]


class ExecutorEdges(unittest.TestCase):
    def hits(self):
        return [
            {
                "recordId": f"r{i}",
                "entity": f"e{i}",
                "score": float(i),
                "tenant": "t",
            }
            for i in range(5)
        ]

    def test_top_k_is_applied_per_source_after_sorting(self):
        out = execute(
            PLAN,
            {"algorithm": "provider_relevance"},
            {},
            GroundingContext("u", "t"),
            {("x", "c"): lambda q, c: self.hits()},
            lambda *a: True,
            "now",
        )

        self.assertEqual(
            [r["entity"] for r in out["results"]],
            ["e4", "e3"],
        )

    def test_provider_relevance_across_sources_needs_normalization(self):
        plan = PLAN[:2] + [
            dict(PLAN[1], source="b")
        ] + PLAN[2:]

        with self.assertRaises(ValueError):
            execute(
                plan,
                {"algorithm": "provider_relevance"},
                {},
                GroundingContext("u", "t"),
                {("x", "c"): lambda q, c: self.hits()},
                lambda *a: True,
                "now",
            )

    def test_zscore_normalization_is_finite_for_constant_scores(self):
        plan = [
            dict(s, scoreNormalization="z_score")
            if s["step"] == "normalize"
            else s
            for s in PLAN
        ]

        same = [
            {
                "recordId": "r",
                "entity": "e",
                "score": 3.0,
                "tenant": "t",
            }
        ]

        out = execute(
            plan,
            {"algorithm": "provider_relevance"},
            {},
            GroundingContext("u", "t"),
            {("x", "c"): lambda q, c: same},
            lambda *a: True,
            "now",
        )

        self.assertEqual(
            out["results"][0]["score"],
            0.0,
        )


if __name__ == "__main__":
    unittest.main()