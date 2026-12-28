"""Registry foundation (spec 5-8; acceptance 23: provider and extension ecosystem)."""

import unittest

import yaml
from support import PLATFORM, PRODUCT_MODEL, compile_with, contract, integration


def adapter(name="custom-adapter", **overrides):
    spec = {
        "integrationKinds": ["database"],
        "provider": {"name": "mysql", "versions": ["8"]},
        "protocol": {"name": "mysql-wire", "versions": ["10"]},
        "interfaces": ["IFoundgineAdapter", "IDatabaseAdapter"],
        "capabilities": [{"id": "query"}],
        "lifecycle": "preview",
        "conformance": {"suites": ["database-query"], "status": "not-run"},
    }
    spec.update(overrides)
    return contract("Adapter", name, spec)


class Registries(unittest.TestCase):
    def test_catalogue_covers_twenty_families(self):
        docs = list(
            yaml.safe_load_all(
                (PLATFORM / "registries" / "providers" / "catalogue.yaml").read_text()
            )
        )
        families = {d["spec"]["family"] for d in docs}
        self.assertEqual(len(families), 20)
        self.assertGreater(len(docs), 300)
        names = {d["metadata"]["name"] for d in docs}
        for service in (
            "aws-s3",
            "aws-sqs",
            "aws-sns",
            "aws-dynamodb",
            "aws-eventbridge",
            "aws-kinesis",
        ):
            self.assertIn(
                service, names
            )  # cloud services are separate provider identities (spec 5.2)
        self.assertNotIn(
            "pgvector", names
        )  # pgvector and AGE are PostgreSQL extensions, not providers

    def test_catalogue_never_overstates_implementation(self):
        result = compile_with()
        self.assertTrue(result.ok)
        for name, provider in result.registries.providers.items():
            if provider.spec["status"] != "registered":
                self.assertTrue(result.registries.adapters_for(name), name)

    def test_new_provider_registers_without_compiler_changes(self):
        provider = contract(
            "Provider",
            "acme-db",
            {
                "family": "relational-databases",
                "integrationKinds": ["database"],
                "protocols": ["postgresql-wire"],
                "status": "adapter-implemented",
                "lifecycle": "experimental",
                "tier": "custom",
            },
        )
        acme = adapter(
            "acme-adapter",
            provider={"name": "acme-db", "versions": ["1"]},
            protocol={"name": "postgresql-wire", "versions": ["3.0"]},
        )
        binding = integration(provider={"name": "acme-db", "version": "1"})
        result = compile_with(provider, acme, PRODUCT_MODEL, binding)
        self.assertTrue(result.ok, result.diagnostics.sorted())
        resolved = result.artifacts["integrations/integration-manifest.v1.json"][
            "entries"
        ]["probe"]["resolution"]
        self.assertEqual(resolved["adapter"], "acme-adapter")

    def test_duplicates_and_unproven_status_are_rejected(self):
        duplicate = contract(
            "Extension",
            "pgvector",
            {"family": "provider-extension", "lifecycle": "experimental"},
        )
        unproven = contract(
            "Provider",
            "ghost",
            {
                "family": "crm",
                "integrationKinds": ["api"],
                "status": "certified",
                "lifecycle": "stable",
            },
        )
        codes = compile_with(duplicate, unproven).diagnostics.error_codes()
        self.assertLessEqual(
            {
                "REGISTRY_DUPLICATE",
                "REGISTRY_STATUS_UNPROVEN",
                "LIFECYCLE_STABLE_UNTESTED",
            },
            codes,
        )

    def test_adapter_conformance_is_mandatory_for_stable_and_certified(self):
        codes = compile_with(
            adapter(lifecycle="stable", tier="certified")
        ).diagnostics.error_codes()
        self.assertLessEqual(
            {"LIFECYCLE_STABLE_UNTESTED", "TIER_CERTIFIED_UNTESTED"}, codes
        )
        passed = adapter(
            lifecycle="stable",
            conformance={"suites": ["database-query"], "status": "passed"},
        )
        self.assertTrue(compile_with(passed).ok)

    def test_adapter_must_implement_kind_and_capability_interfaces(self):
        codes = compile_with(
            adapter(interfaces=["IFoundgineAdapter"])
        ).diagnostics.error_codes()
        self.assertIn("ADAPTER_INTERFACE_MISSING", codes)
        codes = compile_with(
            adapter(capabilities=[{"id": "vector_search"}])
        ).diagnostics.error_codes()
        self.assertIn("ADAPTER_CAPABILITY_INTERFACE", codes)

    def test_adapter_references_are_checked(self):
        codes = compile_with(
            adapter(protocol={"name": "mysql-wire", "versions": ["99"]})
        ).diagnostics.error_codes()
        self.assertIn("ADAPTER_PROTOCOL_VERSION", codes)
        codes = compile_with(
            adapter(provider={"name": "nonesuch", "versions": ["1"]})
        ).diagnostics.error_codes()
        self.assertIn("REGISTRY_REFERENCE_UNKNOWN", codes)

    def test_extension_dependencies_are_registered(self):
        ext = contract(
            "Extension",
            "needs-ghost",
            {"family": "execution", "requires": ["ghost"], "lifecycle": "experimental"},
        )
        self.assertIn(
            "REGISTRY_REFERENCE_UNKNOWN", compile_with(ext).diagnostics.error_codes()
        )


if __name__ == "__main__":
    unittest.main()
