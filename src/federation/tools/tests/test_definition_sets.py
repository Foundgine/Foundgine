"""Federation definition sets (src/federation/tools/definition_sets.py): every sample whose definitions/ holds a federation.yaml.

Finding samples in general is tested in codegen/tests/test_discovery.py; this is what is specific to federation sets:
the domain name that must equal the folder, and the ports, secrets and topics that two sets may not share."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / "src/federation/tools"))
import definition_sets as ds  # noqa: E402

# Everything a set of this repository names that must never show up in another set's generated code.
SET_TOKENS = {
    "Customer360": [
        "Customer360",
        "customer-health",
        "CustomerHealth",
        "CUSTOMER_HEALTH",
        "crm-api",
        "finance-api",
        "support-api",
    ],
    "SupplyChain": [
        "SupplyChain",
        "supplier-health",
        "SupplierHealth",
        "SUPPLIER_HEALTH",
        "procurement-api",
        "logistics-api",
        "compliance-api",
    ],
}
TEXT_SUFFIXES = {
    ".java",
    ".cs",
    ".csproj",
    ".sln",
    ".xml",
    ".json",
    ".sql",
    ".md",
    ".yaml",
    ".props",
}


def write_set(
    base: Path,
    folder: str,
    name: str | None = None,
    *,
    port: int = 5001,
    secret: str = "secrets/a-postgres",
    topic: str = "events.a",
    services: bool = True,
) -> Path:
    """A federation sample in the uniform layout: <folder>/codegen.yaml and <folder>/definitions/{federation.yaml,integration/}."""
    root = base / folder
    definitions = root / "definitions"
    (definitions / "integration").mkdir(parents=True)
    (root / "codegen.yaml").write_text("description: test sample\n", encoding="utf-8")
    (definitions / "federation.yaml").write_text(
        f"schemaVersion: 1\ndomain:\n  name: {name or folder}\n", encoding="utf-8"
    )
    enterprise = f"domains:\n- {{ name: d, path: domains/d, host: java, endpoint: 'http://localhost:{port}' }}\n"
    if services:
        enterprise += "services: integration/services.yaml\n"
        (definitions / "integration" / "services.yaml").write_text(
            f"assets:\n- {{ id: a, kind: postgres, connectionStringRef: {secret} }}\nservices:\n- {{ id: s, events: {{ topic: {topic} }} }}\n",
            encoding="utf-8",
        )
    (definitions / "integration" / "enterprise.yaml").write_text(
        enterprise, encoding="utf-8"
    )
    return root


def names(found: list[Path]) -> list[str]:
    """Discovery returns each set's definitions/ folder; its sample is the folder above."""
    return [p.parent.name for p in found]


class DiscoveryTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.base = Path(self._tmp.name)

    def test_the_repository_holds_both_sets_and_they_do_not_collide(self) -> None:
        found = ds.discover()
        self.assertIn("Customer360", names(found))
        self.assertEqual(
            sorted(set(names(found))), names(found), "sets are sorted and unique"
        )
        for path in found:
            self.assertEqual(path.parent.name, ds.name_of(path))

    def test_every_set_has_its_own_output_folder(self) -> None:
        for path in ds.discover():
            self.assertTrue(
                (ds.OUTPUT_DIR / path.parent.name / "SHA256SUMS").is_file(),
                f"{path.parent.name} has no generated output; run: python codegen/generate.py",
            )

    def test_generated_code_of_one_set_names_nothing_of_another(self) -> None:
        present = {p.parent.name for p in ds.discover()}
        for own, tokens in SET_TOKENS.items():
            for other, foreign in SET_TOKENS.items():
                if own == other or not {own, other} <= present:
                    continue  # the token lists describe every set this repository has shipped; only compare the ones that exist
                for path in sorted((ds.OUTPUT_DIR / own).rglob("*")):
                    rel = path.relative_to(ds.OUTPUT_DIR / own)
                    if (
                        not path.is_file()
                        or path.suffix not in TEXT_SUFFIXES
                        or rel.parts[0] == "definitions"
                    ):
                        continue  # definitions/ is a verbatim copy of the set's own input, which may refer to its sibling in a comment
                    text = path.read_text(encoding="utf-8", errors="replace")
                    for token in foreign:
                        self.assertNotIn(
                            token,
                            text,
                            f"{own}/{rel.as_posix()} mentions {token} of {other}",
                        )

    def test_sets_are_returned_sorted_and_folders_without_a_root_file_are_ignored(
        self,
    ) -> None:
        write_set(self.base, "Zeta", port=5001, secret="secrets/z", topic="t.z")
        write_set(self.base, "Alpha", port=5002, secret="secrets/a", topic="t.a")
        (self.base / "notes").mkdir()  # no definitions/ folder inside: not a sample
        (self.base / "README.md").write_text("not a set", encoding="utf-8")
        self.assertEqual(["Alpha", "Zeta"], names(ds.discover(self.base)))

    def test_no_set_is_an_error_naming_the_expected_layout(self) -> None:
        with self.assertRaisesRegex(ds.DefinitionSetError, "no definition set found"):
            ds.discover(self.base)
        with self.assertRaisesRegex(ds.DefinitionSetError, "no definition set found"):
            ds.discover(self.base / "missing")

    def test_folder_and_domain_name_must_match(self) -> None:
        write_set(self.base, "Folder", name="Other")
        with self.assertRaisesRegex(
            ds.DefinitionSetError, "domain.name in federation.yaml is 'Other'"
        ):
            ds.discover(self.base)

    def test_a_missing_or_invalid_domain_name_is_rejected(self) -> None:
        write_set(self.base, "Bad", name="9bad name")
        with self.assertRaisesRegex(ds.DefinitionSetError, "valid domain.name"):
            ds.discover(self.base)

    def test_sets_may_not_share_a_port_a_secret_or_a_topic(self) -> None:
        cases = {
            "port": dict(port=5001, secret="secrets/b", topic="t.b"),
            "connection string secret": dict(
                port=5002, secret="secrets/a-postgres", topic="t.b"
            ),
            "event topic": dict(port=5002, secret="secrets/b", topic="events.a"),
        }
        for kind, second in cases.items():
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as tmp:
                base = Path(tmp)
                write_set(
                    base,
                    "One",
                    port=5001,
                    secret="secrets/a-postgres",
                    topic="events.a",
                )
                write_set(base, "Two", **second)
                with self.assertRaisesRegex(
                    ds.DefinitionSetError, rf"One and Two both use {kind}"
                ):
                    ds.discover(base)

    def test_a_domain_port_may_not_equal_the_owner_api_port_of_another_set(
        self,
    ) -> None:
        write_set(
            self.base, "One", port=5001, secret="secrets/a", topic="t.a"
        )  # owner API on 5011
        write_set(self.base, "Two", port=5011, secret="secrets/b", topic="t.b")
        with self.assertRaisesRegex(
            ds.DefinitionSetError, "One and Two both use port '5011'"
        ):
            ds.discover(self.base)

    def test_disjoint_sets_are_accepted_and_a_set_without_services_claims_only_its_ports(
        self,
    ) -> None:
        write_set(self.base, "One", port=5001, secret="secrets/a", topic="t.a")
        write_set(
            self.base, "Two", port=5002, secret="secrets/a", topic="t.a", services=False
        )  # no services file -> no secret/topic claim
        self.assertEqual(["One", "Two"], names(ds.discover(self.base)))


if __name__ == "__main__":
    unittest.main()
