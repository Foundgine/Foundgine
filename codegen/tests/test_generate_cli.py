"""codegen/generate.py as a user runs it: routing by kind, --check, --list, --only, --clean. Writes only to temporary folders."""

from __future__ import annotations

import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GENERATE = ROOT / "codegen" / "generate.py"
sys.path.insert(0, str(ROOT / "codegen"))
import generate  # noqa: E402
from foundgine_codegen import discovery, sums  # noqa: E402


def cli(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(GENERATE), *args], cwd=ROOT, capture_output=True, text=True
    )


class Routing(unittest.TestCase):
    def test_list_names_every_sample_with_its_kind_and_output(self) -> None:
        result = cli("--list")
        self.assertEqual(0, result.returncode, result.stderr)
        for sample in discovery.discover():
            self.assertRegex(
                result.stdout,
                rf"(?m)^{sample.name}\s+{sample.kind}\s+codegen/input/{sample.name}\s+->\s+codegen/output/{sample.name}$",
            )

    def test_an_unknown_sample_is_refused_and_names_what_exists(self) -> None:
        result = cli("--only", "nope", "--check")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("unknown sample(s): nope", result.stderr)
        self.assertIn("mapping-benchmark", result.stderr)

    def test_a_contract_sample_is_written_to_output_dir_slash_name_with_checksums_and_then_checks_clean(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            made = cli("--only", "high-assurance-banking", "--output-dir", tmp)
            self.assertEqual(0, made.returncode, made.stderr)
            out = Path(tmp) / "high-assurance-banking"
            self.assertTrue((out / "csharp" / "Contracts.g.cs").is_file())
            self.assertTrue((out / sums.NAME).is_file())
            self.assertEqual(
                [p.name for p in Path(tmp).iterdir()],
                ["high-assurance-banking"],
                "only the selected sample is written",
            )
            checked = cli(
                "--only", "high-assurance-banking", "--output-dir", tmp, "--check"
            )
            self.assertEqual(0, checked.returncode, checked.stderr)

    def test_check_fails_when_a_generated_file_is_edited_deleted_or_added(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(
                0, cli("--only", "mapping-benchmark", "--output-dir", tmp).returncode
            )
            out = Path(tmp) / "mapping-benchmark"
            target = out / "csharp" / "Contracts.g.cs"
            original = target.read_bytes()
            for label, damage, repair in (
                (
                    "edited",
                    lambda: target.write_bytes(original + b"// hand edit\n"),
                    lambda: target.write_bytes(original),
                ),
                (
                    "deleted",
                    lambda: target.unlink(),
                    lambda: target.write_bytes(original),
                ),
                (
                    "added",
                    lambda: (out / "csharp" / "Extra.g.cs").write_text(
                        "x", encoding="utf-8"
                    ),
                    lambda: (out / "csharp" / "Extra.g.cs").unlink(),
                ),
            ):
                with self.subTest(label):
                    damage()
                    result = cli(
                        "--only", "mapping-benchmark", "--output-dir", tmp, "--check"
                    )
                    self.assertEqual(1, result.returncode, result.stdout)
                    self.assertIn("stale generated files", result.stderr)
                    repair()
            self.assertEqual(
                0,
                cli(
                    "--only", "mapping-benchmark", "--output-dir", tmp, "--check"
                ).returncode,
            )

    def test_check_writes_nothing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            result = cli("--only", "mapping-benchmark", "--output-dir", tmp, "--check")
            self.assertEqual(1, result.returncode)
            self.assertEqual([], list(Path(tmp).iterdir()))

    def test_build_products_in_an_output_folder_do_not_make_it_stale(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(
                0, cli("--only", "mapping-benchmark", "--output-dir", tmp).returncode
            )
            for build in ("csharp/bin/x.dll", "csharp/obj/x.json", "classes/A.class"):
                path = Path(tmp) / "mapping-benchmark" / build
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"x")
            self.assertEqual(
                0,
                cli(
                    "--only", "mapping-benchmark", "--output-dir", tmp, "--check"
                ).returncode,
            )

    def test_regenerating_refuses_to_replace_a_folder_it_did_not_write(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            foreign = Path(tmp) / "mapping-benchmark"
            foreign.mkdir()
            (foreign / "mine.txt").write_text("precious", encoding="utf-8")
            result = cli("--only", "mapping-benchmark", "--output-dir", tmp)
            self.assertNotEqual(0, result.returncode)
            self.assertIn("was not generated by this tool", result.stderr)
            self.assertEqual(
                "precious", (foreign / "mine.txt").read_text(encoding="utf-8")
            )

    def test_flag_combinations_that_make_no_sense_are_refused(self) -> None:
        for args in (["--clean", "--check"], ["--dry-run"], ["--yes"]):
            with self.subTest(args):
                self.assertEqual(2, cli(*args).returncode)

    def test_the_federation_sample_validates_before_it_generates(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            result = cli("--only", "Customer360", "--output-dir", tmp)
            self.assertEqual(0, result.returncode, result.stderr)
            order = re.findall(r"(?m)^\$ python \S*?([a-z_]+\.py)\b", result.stdout)
            self.assertEqual(
                [
                    "platform_check.py",
                    "generate_catalog.py",
                    "sync_codegen.py",
                    "generate_project.py",
                    "generate_run.py",
                ],
                order,
            )
            self.assertTrue(
                (Path(tmp) / "Customer360" / "sync" / "sync-plan.v1.json").is_file()
            )
            self.assertEqual(
                0,
                cli("--only", "Customer360", "--output-dir", tmp, "--check").returncode,
            )
            (
                Path(tmp) / "Customer360" / "sync" / "kafka" / "topics.v1.json"
            ).write_text("{}", encoding="utf-8")
            self.assertEqual(
                1,
                cli("--only", "Customer360", "--output-dir", tmp, "--check").returncode,
            )


class Clean(unittest.TestCase):
    def test_clean_lists_only_generated_files_and_keeps_yaml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            (out / "shop" / "csharp").mkdir(parents=True)
            (out / "shop" / "csharp" / "A.g.cs").write_text("x", encoding="utf-8")
            (out / "shop" / "definitions").mkdir()
            (out / "shop" / "definitions" / "federation.yaml").write_text(
                "a: 1\n", encoding="utf-8"
            )
            files, kept = generate.clean_targets(out)
            self.assertIn(out / "shop" / "csharp" / "A.g.cs", files)
            self.assertEqual([out / "shop" / "definitions" / "federation.yaml"], kept)
            self.assertNotIn(kept[0], files)

    def test_clean_never_targets_an_input_folder(self) -> None:
        files, _ = generate.clean_targets(discovery.OUTPUT_DIR)
        for folder in (discovery.INPUT_DIR,):
            self.assertEqual(
                [],
                [
                    f
                    for f in files
                    if folder in f.parents and "__pycache__" not in f.parts
                ],
                f"{folder} must be untouched",
            )
        for f in files:
            self.assertTrue(
                discovery.OUTPUT_DIR in f.parents or "__pycache__" in f.parts, f
            )

    def test_dry_run_deletes_nothing_and_without_confirmation_nothing_is_deleted(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "x").mkdir()
            (Path(tmp) / "x" / "a.g.cs").write_text("x", encoding="utf-8")
            dry = cli("--clean", "--dry-run", "--output-dir", tmp)
            self.assertEqual(0, dry.returncode)
            self.assertIn("dry run: nothing was deleted", dry.stdout)
            blind = cli("--clean", "--output-dir", tmp)  # stdin is not a terminal here
            self.assertNotEqual(0, blind.returncode)
            self.assertIn("refusing to delete without confirmation", blind.stderr)
            self.assertTrue((Path(tmp) / "x" / "a.g.cs").is_file())

    def test_clean_yes_deletes_output_and_prunes_empty_folders_but_never_yaml(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "output"
            (out / "x" / "deep").mkdir(parents=True)
            (out / "x" / "deep" / "a.g.cs").write_text("x", encoding="utf-8")
            (out / "x" / "keep.yaml").write_text("a: 1\n", encoding="utf-8")
            result = cli("--clean", "--yes", "--output-dir", str(out))
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertFalse((out / "x" / "deep").exists())
            self.assertTrue((out / "x" / "keep.yaml").is_file())


if __name__ == "__main__":
    unittest.main()
