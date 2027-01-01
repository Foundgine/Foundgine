"""Protocol, provider, adapter, extension and capability resolution (spec 5-8, compiler passes 4-10)."""

import unittest
import sys
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from support import PRODUCT_MODEL, compile_with, integration


class Resolution(unittest.TestCase):
    def test_reference_integrations_resolve(self):
        result = compile_with(examples=True)
        self.assertTrue(result.ok, result.diagnostics.sorted())
        entries = result.artifacts["integrations/integration-manifest.v1.json"][
            "entries"
        ]
        self.assertEqual(
            entries["product-database"]["resolution"],
            {
                "kind": "database",
                "protocol": "postgresql-wire",
                "protocolVersion": "3.0",
                "provider": "postgresql",
                "providerVersion": "16",
                "adapter": "foundgine-postgresql",
                "adapterVersion": "3.5.1",
                "capabilities": ["mutation", "query", "transaction"],
                "extensions": [],
            },
        )
        self.assertEqual(
            entries["product-vectors"]["resolution"]["adapter"], "foundgine-pgvector"
        )
        self.assertEqual(
            entries["product-graph"]["resolution"]["adapter"],
            "foundgine-postgresql-age",
        )
        self.assertEqual(
            entries["product-search"]["resolution"]["adapter"],
            "foundgine-elasticsearch",
        )
        self.assertEqual(
            entries["customer-database"]["resolution"]["protocolVersion"], "3.0"
        )  # inferred
        self.assertEqual(
            entries["customer-database"]["model"], "Example.Integration.Customer@v1"
        )

    def test_unsupported_capability_is_rejected_with_a_hint(self):
        result = compile_with(
            PRODUCT_MODEL,
            integration(integrationKind="grounding", capabilities=["lexical_search"]),
        )
        errors = [
            d for d in result.diagnostics.errors if d.code == "CAPABILITY_UNSUPPORTED"
        ]
        self.assertTrue(
            errors and "postgresql-fts" in errors[0].message,
            result.diagnostics.sorted(),
        )

    def test_extension_enables_the_capability(self):
        result = compile_with(
            PRODUCT_MODEL,
            integration(
                integrationKind="grounding",
                extensions=["postgresql-fts"],
                capabilities=["lexical_search"],
            ),
        )
        self.assertTrue(result.ok, result.diagnostics.sorted())

    def test_catalogue_only_provider_has_no_adapter(self):
        snippet = integration(
            provider={"name": "mysql", "version": "8"},
            protocol={"name": "mysql-wire", "version": "10"},
        )
        result = compile_with(PRODUCT_MODEL, snippet)
        self.assertIn("ADAPTER_NOT_FOUND", result.diagnostics.error_codes())

    def test_ambiguous_adapters_need_a_name(self):
        snippet = integration(
            integrationKind="grounding",
            capabilities=["structured_query"],
            extensions=["pgvector"],
        )
        result = compile_with(PRODUCT_MODEL, snippet)
        self.assertIn("ADAPTER_AMBIGUOUS", result.diagnostics.error_codes())
        named = integration(
            integrationKind="grounding",
            capabilities=["structured_query"],
            extensions=["pgvector"],
            adapter={"name": "foundgine-pgvector"},
        )
        self.assertTrue(compile_with(PRODUCT_MODEL, named).ok)

    def test_compatibility_errors(self):
        cases = {
            "KIND_UNKNOWN": integration(integrationKind="teleport"),
            "MODEL_UNKNOWN": integration(model="Catalog.Nothing@v1"),
            "PROTOCOL_UNKNOWN": integration(protocol={"name": "carrier-pigeon"}),
            "PROVIDER_UNKNOWN": integration(provider={"name": "nonesuch"}),
            "CAPABILITY_UNKNOWN": integration(capabilities=["teleport"]),
            "PROTOCOL_KIND_MISMATCH": integration(
                protocol={"name": "kafka", "version": "3"}
            ),
            "PROVIDER_PROTOCOL_MISMATCH": integration(
                protocol={"name": "tds", "version": "8.0"}
            ),
            "PROTOCOL_VERSION_UNSUPPORTED": integration(
                protocol={"name": "postgresql-wire", "version": "2.0"}
            ),
            "PROVIDER_VERSION_UNSUPPORTED": integration(
                provider={"name": "postgresql", "version": "9"}
            ),
            "PROTOCOL_CAPABILITY_MISMATCH": integration(capabilities=["publish"]),
            "EXTENSION_UNKNOWN": integration(extensions=["warp-drive"]),
            "EXTENSION_INCOMPATIBLE": integration(
                integrationKind="search",
                protocol={"name": "elasticsearch-rest", "version": "8"},
                provider={"name": "elasticsearch", "version": "8"},
                extensions=["pgvector"],
                capabilities=["search_query"],
            ),
            "EXTENSION_DEPENDENCY_MISSING": integration(
                integrationKind="grounding",
                extensions=["pgvectorscale"],
                capabilities=["vector_search"],
            ),
            "AUTHENTICATION_UNKNOWN": integration(authenticationRef="format-json"),
            "AUTHENTICATION_UNSUPPORTED": integration(authenticationRef="oauth2"),
        }
        for code, snippet in cases.items():
            with self.subTest(code=code):
                result = compile_with(PRODUCT_MODEL, snippet)
                self.assertIn(
                    code, result.diagnostics.error_codes(), result.diagnostics.sorted()
                )

    def test_retired_and_deprecated_lifecycle(self):
        from support import contract

        ext = contract(
            "Extension",
            "old-thing",
            {
                "family": "provider-extension",
                "appliesTo": ["postgresql"],
                "lifecycle": "retired",
            },
        )
        result = compile_with(ext, PRODUCT_MODEL, integration(extensions=["old-thing"]))
        self.assertIn("LIFECYCLE_RETIRED", result.diagnostics.error_codes())
        ext = ext.replace("retired", "deprecated")
        result = compile_with(ext, PRODUCT_MODEL, integration(extensions=["old-thing"]))
        self.assertTrue(result.ok)
        self.assertIn("LIFECYCLE_DEPRECATED", result.diagnostics.codes())


if __name__ == "__main__":
    unittest.main()
