"""Contract enforcement (spec 4; acceptance 23: contract enforcement)."""

import unittest

from support import PLATFORM, PRODUCT_MODEL, compile_with, contract, integration

from foundgine_platform.contracts import SchemaRegistry, discover
from foundgine_platform.schema_validation import SUPPORTED_KEYWORDS, keywords_used


class ContractEnforcement(unittest.TestCase):
    def test_baseline_registries_compile(self):
        result = compile_with()
        self.assertTrue(result.ok, result.diagnostics.sorted())

    def test_invalid_yaml_is_rejected(self):
        result = compile_with("apiVersion: foundgine.io/v1\nkind: [unclosed\n")
        self.assertIn("YAML_INVALID", result.diagnostics.error_codes())

    def test_duplicate_keys_are_rejected(self):
        result = compile_with(
            PRODUCT_MODEL.replace(
                "  domain: Catalog\n", "  domain: Catalog\n  domain: Other\n"
            )
        )
        self.assertIn("YAML_INVALID", result.diagnostics.error_codes())

    def test_unknown_fields_are_rejected_at_closed_boundaries(self):
        result = compile_with(
            PRODUCT_MODEL.replace(
                "  identity: [Id]\n", "  identity: [Id]\n  colour: red\n"
            )
        )
        errors = [e for e in result.diagnostics.errors if e.code == "SCHEMA_VIOLATION"]
        self.assertTrue(
            errors and "colour" in errors[0].message, result.diagnostics.sorted()
        )

    def test_invalid_structure_fails_schema_validation(self):
        result = compile_with(PRODUCT_MODEL, integration(capabilities=[]))
        self.assertIn("SCHEMA_VIOLATION", result.diagnostics.error_codes())

    def test_unknown_kind_and_api_version(self):
        self.assertIn(
            "CONTRACT_KIND_UNKNOWN",
            compile_with(contract("Teleporter", "x", {})).diagnostics.error_codes(),
        )
        bad = PRODUCT_MODEL.replace(
            "apiVersion: foundgine.io/v1", "apiVersion: foundgine.io/v0"
        )
        self.assertIn(
            "CONTRACT_API_VERSION", compile_with(bad).diagnostics.error_codes()
        )

    def test_directory_discovery_ignores_ordinary_yaml_v1_configuration(self):
        import tempfile
        from pathlib import Path

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ordinary = root / "runtime.yaml"
            ordinary.write_text(
                "apiVersion: v1\ndomain:\n  namespace: Shop\nmodels: []\n",
                encoding="utf-8",
            )
            self.assertEqual(discover([root]), [])
            # Explicit file paths are never silently filtered; strict validation applies.
            self.assertEqual(discover([ordinary]), [ordinary])
            from foundgine_platform.contracts import parse_documents, validate_document
            from foundgine_platform.diagnostics import Diagnostics

            diagnostics = Diagnostics()
            validate_document(
                parse_documents(ordinary.read_text(encoding="utf-8"))[0],
                str(ordinary),
                SchemaRegistry(),
                diagnostics,
            )
            self.assertIn("CONTRACT_API_VERSION", diagnostics.error_codes())

    def test_yaml_1_2_booleans(self):
        # 'yes' is a string in YAML 1.2, so a boolean field given 'yes' fails the schema instead of silently passing.
        model = PRODUCT_MODEL.replace(
            "      type: uuid\n      required: true",
            "      type: uuid\n      required: yes",
        )
        self.assertIn("SCHEMA_VIOLATION", compile_with(model).diagnostics.error_codes())

    def test_inline_credentials_are_rejected(self):
        snippet = integration(
            connection={"secretRef": "secrets/x", "target": "eyJhbGciOiJIUzI1NiJ9abc"},
            authenticationRef="basic",
        )
        self.assertIn(
            "CREDENTIAL_INLINE",
            compile_with(PRODUCT_MODEL, snippet).diagnostics.error_codes(),
        )

    def test_secret_refs_only(self):
        snippet = integration(
            connection={"secretRef": "hunter2"}, authenticationRef="basic"
        )
        self.assertIn(
            "SCHEMA_VIOLATION",
            compile_with(PRODUCT_MODEL, snippet).diagnostics.error_codes(),
        )

    def test_schemas_only_use_supported_keywords(self):
        registry = SchemaRegistry()
        used = set()
        for schema in registry.schemas.values():
            keywords_used(schema, used)
        self.assertLessEqual(used, SUPPORTED_KEYWORDS)

    def test_every_kind_has_a_schema(self):
        from foundgine_platform.contracts import SCHEMA_BY_KIND

        for relative in SCHEMA_BY_KIND.values():
            self.assertTrue(
                (PLATFORM / "contracts" / "schemas" / relative).exists(), relative
            )


if __name__ == "__main__":
    unittest.main()
