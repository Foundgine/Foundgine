"""Deterministic compilation (spec 15.2, 16; acceptance 23: deterministic compilation)."""

import json
import re
import unittest
import sys
from pathlib import Path

# Make shared test helpers importable on Windows and Linux.
TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from support import EXAMPLES, OUTPUT, PRODUCT_MODEL, compile_with, integration

from foundgine_platform.resolution import CREDENTIAL_MATERIAL


class Determinism(unittest.TestCase):
    def test_unchanged_inputs_produce_identical_artifacts(self):
        self.assertEqual(
            compile_with(examples=True).render(), compile_with(examples=True).render()
        )

    def test_changed_contract_changes_fingerprints(self):
        base = compile_with(PRODUCT_MODEL, integration())
        changed = compile_with(
            PRODUCT_MODEL,
            integration(propertyMappings={"Id": "id", "Sku": "sku", "Name": "title"}),
        )
        a, b = base.artifacts["manifest.v1.json"], changed.artifacts["manifest.v1.json"]
        self.assertNotEqual(a["fingerprint"], b["fingerprint"])
        self.assertNotEqual(
            a["contracts"]["Integration/probe"]["fingerprint"],
            b["contracts"]["Integration/probe"]["fingerprint"],
        )
        self.assertEqual(
            a["contracts"]["Model/catalog-product-v1"],
            b["contracts"]["Model/catalog-product-v1"],
        )

    def test_versions_and_security_are_recorded(self):
        manifest = compile_with(examples=True).artifacts["manifest.v1.json"]
        self.assertEqual(
            manifest["dependencies"]["adapters"]["foundgine-pgvector"], "3.5.0"
        )
        self.assertIn("pgvector", manifest["dependencies"]["extensions"])
        self.assertIn("vector_search", manifest["dependencies"]["capabilities"])
        self.assertTrue(manifest["security"]["groundingAuthorizationBeforeAiContext"])

    def test_no_timestamps_paths_or_credentials_in_artifacts(self):
        for relative, data in compile_with(examples=True).render().items():
            text = data.decode("utf-8")
            self.assertFalse("/home/" in text, relative)
            self.assertIsNone(
                re.search(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}", text), relative
            )
            self.assertIsNone(CREDENTIAL_MATERIAL.search(text), relative)

    def test_committed_example_artifacts_are_current(self):
        rendered = compile_with(examples=True).render()
        generated = OUTPUT / "product-catalog" / "platform"
        on_disk = {
            p.relative_to(generated).as_posix() for p in generated.rglob("*.json")
        }
        self.assertEqual(on_disk, set(rendered))
        for relative, data in rendered.items():
            self.assertEqual(
                (generated / relative).read_bytes(),
                data,
                f"{relative} is stale; run src/platform/run.sh --regenerate",
            )
        json.loads(rendered["manifest.v1.json"])


if __name__ == "__main__":
    unittest.main()
