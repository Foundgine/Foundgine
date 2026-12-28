"""Sample discovery (foundgine_codegen/discovery.py) on temporary trees: layout rules, manifests, precedence, collisions."""

from __future__ import annotations

import sys
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "codegen"))
from foundgine_codegen import discovery as d  # noqa: E402

CONTRACT = "apiVersion: foundgine.io/v1\nkind: Model\nmetadata: {name: x}\nspec: {}\n"


def sample(
    base: Path,
    name: str,
    *,
    manifest: str | None = "description: a sample\n",
    files: dict[str, str] | None = None,
    federation: str | None = None,
) -> Path:
    root = base / name
    (root / "definitions").mkdir(parents=True)
    if manifest is not None:
        (root / "codegen.yaml").write_text(manifest, encoding="utf-8")
    if federation is not None:
        (root / "definitions" / "federation.yaml").write_text(
            federation, encoding="utf-8"
        )
    else:
        (root / "definitions" / "a.yaml").write_text(CONTRACT, encoding="utf-8")
    for relative, text in (files or {}).items():
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    return root


class Base(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.base = Path(self._tmp.name)

    def issues(self, root: Path) -> str:
        return "; ".join(d.problems(root))


class Layout(Base):
    def test_a_valid_contract_sample_has_no_problems_and_is_found(self) -> None:
        sample(self.base, "shop")
        found = d.discover(self.base)
        self.assertEqual(["shop"], [s.name for s in found])
        self.assertEqual(d.CONTRACTS, found[0].kind)
        self.assertEqual("a sample", found[0].description)

    def test_federation_is_decided_by_federation_yaml_in_definitions(self) -> None:
        sample(self.base, "Acme", federation="domain: {name: Acme}\n")
        self.assertEqual(d.FEDERATION, d.discover(self.base)[0].kind)

    def test_entries_outside_the_layout_are_reported(self) -> None:
        root = sample(self.base, "shop")
        (root / "notes.txt").write_text("x", encoding="utf-8")
        self.assertIn(
            "shop/notes.txt: not part of the sample layout", self.issues(root)
        )

    def test_a_folder_without_definitions_is_not_a_candidate_but_reading_it_is_an_error(
        self,
    ) -> None:
        (self.base / "empty").mkdir()
        self.assertEqual([], d.candidates(self.base))
        self.assertIn("has no definitions/ folder", self.issues(self.base / "empty"))

    def test_generated_files_in_the_inputs_are_rejected(self) -> None:
        for generated in (
            "SHA256SUMS",
            "generated/x.json",
            "Foo.g.cs",
            "Bar.g.java",
            "bin/x.dll",
            "obj/x.dll",
            "__pycache__/x.pyc",
        ):
            with self.subTest(generated), tempfile.TemporaryDirectory() as tmp:
                root = sample(
                    Path(tmp), "shop", files={f"definitions/{generated}": "x"}
                )
                self.assertIn(
                    "generated output does not belong in the inputs", self.issues(root)
                )

    def test_reference_files_may_be_anything(self) -> None:
        root = sample(
            self.base,
            "shop",
            files={
                "reference/schema.sql": "select 1;",
                "reference/generated/ok.txt": "x",
            },
        )
        self.assertEqual("", self.issues(root))

    def test_sample_names_follow_the_name_rule(self) -> None:
        for bad in ("9shop", "sh op", "-shop"):
            with self.subTest(bad), tempfile.TemporaryDirectory() as tmp:
                self.assertIn(
                    "a sample name is letters", self.issues(sample(Path(tmp), bad))
                )
        for good in ("Shop", "shop-2", "shop_2"):
            with self.subTest(good), tempfile.TemporaryDirectory() as tmp:
                self.assertEqual("", self.issues(sample(Path(tmp), good)))

    def test_a_contract_sample_needs_contracts_or_roots(self) -> None:
        root = sample(self.base, "shop")
        (root / "definitions" / "a.yaml").write_text("just: data\n", encoding="utf-8")
        with self.assertRaisesRegex(d.DiscoveryError, "has no foundgine.root.yaml"):
            d.read(root)

    def test_a_root_file_alone_is_enough(self) -> None:
        root = sample(self.base, "shop")
        (root / "definitions" / "a.yaml").unlink()
        (root / "definitions" / "foundgine.root.yaml").write_text(
            "schemaVersion: 1\n", encoding="utf-8"
        )
        self.assertEqual("shop", d.read(root).name)


class Manifest(Base):
    def test_the_manifest_is_optional_for_a_dropped_in_sample(self) -> None:
        root = sample(self.base, "shop", manifest=None)
        self.assertEqual("", d.read(root).description)

    def test_an_empty_manifest_is_valid(self) -> None:
        self.assertEqual("", self.issues(sample(self.base, "shop", manifest="")))

    def test_unknown_keys_are_reported(self) -> None:
        self.assertIn(
            "unknown key `colour`",
            self.issues(sample(self.base, "shop", manifest="colour: red\n")),
        )

    def test_the_description_must_be_a_non_empty_string(self) -> None:
        for bad in ("description: 3\n", "description: '  '\n"):
            with self.subTest(bad), tempfile.TemporaryDirectory() as tmp:
                self.assertIn(
                    "`description` must be a non-empty string",
                    self.issues(sample(Path(tmp), "shop", manifest=bad)),
                )

    def test_a_manifest_that_is_not_a_mapping_or_not_yaml_is_reported_not_raised(
        self,
    ) -> None:
        self.assertIn(
            "expected a mapping", self.issues(sample(self.base, "a", manifest="- 1\n"))
        )
        self.assertIn(
            "not valid YAML", self.issues(sample(self.base, "b", manifest="a: [\n"))
        )

    def test_lists_must_be_lists_of_paths(self) -> None:
        self.assertIn(
            "`mirrors` must be a list of paths",
            self.issues(sample(self.base, "shop", manifest="mirrors: src\n")),
        )

    def test_mirrors_must_exist_in_the_repository(self) -> None:
        self.assertIn(
            "`mirrors` names src/does/not/exist, which does not exist",
            self.issues(
                sample(self.base, "shop", manifest="mirrors: [src/does/not/exist]\n")
            ),
        )
        self.assertEqual(
            "",
            self.issues(
                sample(self.base / "ok", "shop", manifest="mirrors: [src/federation]\n")
            ),
        )

    def test_paths_may_not_escape_or_be_absolute(self) -> None:
        for bad in ("../../etc", "/etc"):
            with self.subTest(bad), tempfile.TemporaryDirectory() as tmp:
                self.assertIn(
                    "must be a relative path inside",
                    self.issues(
                        sample(Path(tmp), "shop", manifest=f"mirrors: ['{bad}']\n")
                    ),
                )

    def test_roots_are_relative_to_definitions(self) -> None:
        ok = sample(self.base, "ok", manifest="roots: [a.yaml]\n")
        self.assertEqual(("a.yaml",), d.read(ok).roots)
        self.assertEqual([ok / "definitions" / "a.yaml"], d.read(ok).root_paths)
        self.assertIn(
            "`roots` names missing.yaml",
            self.issues(sample(self.base, "bad", manifest="roots: [missing.yaml]\n")),
        )

    def test_contract_only_keys_are_rejected_on_a_federation_sample(self) -> None:
        root = sample(
            self.base,
            "Acme",
            manifest="roots: [federation.yaml]\n",
            federation="domain: {name: Acme}\n",
        )
        self.assertIn("`roots` only applies to contract samples", self.issues(root))


class Federation(Base):
    def test_domain_name_must_be_valid_and_equal_the_folder(self) -> None:
        with self.assertRaisesRegex(
            d.DiscoveryError, "domain.name in federation.yaml is 'Other'"
        ):
            d.read(sample(self.base, "One", federation="domain: {name: Other}\n"))
        with self.assertRaisesRegex(d.DiscoveryError, "needs a valid domain.name"):
            d.read(sample(self.base, "Two", federation="domain: {}\n"))
        with self.assertRaisesRegex(d.DiscoveryError, "needs a valid domain.name"):
            d.read(sample(self.base, "Three", federation="domain: {name: '9 bad'}\n"))


class Collisions(Base):
    def test_samples_are_read_from_one_input_folder_and_sorted(self) -> None:
        inputs = self.base / "input"
        sample(inputs, "zeta")
        sample(inputs, "alpha")
        with mock.patch.object(d, "INPUT_DIR", inputs):
            self.assertEqual(["alpha", "zeta"], [s.name for s in d.discover()])
            self.assertEqual(inputs / "zeta", d.locate("zeta").path)

    def test_locating_an_unknown_sample_names_the_input_folder(self) -> None:
        with self.assertRaisesRegex(
            d.DiscoveryError, r"codegen/input/nope/definitions/"
        ):
            d.locate("nope")

    def test_an_earlier_input_folder_is_reported_not_ignored(self) -> None:
        inputs = self.base / "input"
        for old in d.RETIRED_DIRS:
            with self.subTest(old=old), mock.patch.object(d, "ROOT", self.base):
                sample(self.base / "codegen" / old, "shop")
                with mock.patch.object(d, "INPUT_DIR", inputs):
                    with self.assertRaisesRegex(
                        d.DiscoveryError, f"codegen/{old}/<name>/ is retired"
                    ):
                        d.discover()
                shutil.rmtree(self.base / "codegen")

    def test_names_that_differ_only_by_case_are_rejected(self) -> None:
        inputs = self.base / "input"
        sample(inputs, "Shop")
        sample(inputs, "shop")
        with mock.patch.object(d, "INPUT_DIR", inputs):
            with self.assertRaisesRegex(d.DiscoveryError, "differ only by case"):
                d.discover()

    def test_contract_samples_may_not_share_a_namespace(self) -> None:
        sample(self.base, "supply-chain")
        sample(self.base, "supply_chain")
        with self.assertRaisesRegex(
            d.DiscoveryError, "same C# namespace and Java package \\(SupplyChain\\)"
        ):
            d.discover(self.base)

    def test_a_java_keyword_cannot_name_a_contract_sample(self) -> None:
        for word in ("default", "class", "package", "new", "record"):
            with self.subTest(word), tempfile.TemporaryDirectory() as tmp:
                self.assertIn("is a Java keyword", self.issues(sample(Path(tmp), word)))

    def test_nothing_found_is_an_error_unless_not_required(self) -> None:
        with self.assertRaisesRegex(d.DiscoveryError, "no sample found"):
            d.discover(self.base)
        self.assertEqual([], d.discover(self.base, required=False))

    def test_the_retired_apps_folder_is_an_error_with_the_migration_path(self) -> None:
        legacy = self.base / "codegen" / "apps" / "Old" / "definitions"
        legacy.mkdir(parents=True)
        (legacy / "foundgine.root.yaml").write_text("", encoding="utf-8")
        with mock.patch.object(d, "ROOT", self.base):
            with self.assertRaisesRegex(
                d.DiscoveryError, "codegen/apps/<name>/ is retired"
            ):
                d.discover()

    def test_empty_folders_left_in_a_retired_location_are_ignored(self) -> None:
        inputs = self.base / "input"
        sample(inputs, "shop")
        (self.base / "codegen" / "apps" / "Old" / "definitions" / "domains").mkdir(
            parents=True
        )
        with (
            mock.patch.object(d, "ROOT", self.base),
            mock.patch.object(d, "INPUT_DIR", inputs),
        ):
            self.assertEqual(["shop"], [s.name for s in d.discover()])

    def test_kind_filter(self) -> None:
        sample(self.base, "shop")
        sample(self.base, "Acme", federation="domain: {name: Acme}\n")
        self.assertEqual(
            ["Acme"], [s.name for s in d.discover(self.base, kind=d.FEDERATION)]
        )
        self.assertEqual(
            ["shop"], [s.name for s in d.discover(self.base, kind=d.CONTRACTS)]
        )


if __name__ == "__main__":
    unittest.main()
