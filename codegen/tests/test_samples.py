"""Things that are known at generation time, checked for every sample the repository ships.

Nothing here needs a compiler: it reads the YAML (codegen/input/<n>/) and what the generators wrote (codegen/output/<n>/).
If one of these fails after you changed YAML, run `python codegen/generate.py` and commit the output.
"""

from __future__ import annotations

import hashlib
import json
import re
import shutil
import sys
import unittest
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "codegen"))
from foundgine_codegen import contracts_gen as gen, contract_sample, discovery, sums  # noqa: E402

SAMPLES = discovery.discover()
CONTRACTS = [s for s in SAMPLES if s.kind == discovery.CONTRACTS]
FEDERATION = [s for s in SAMPLES if s.kind == discovery.FEDERATION]
OUTPUT = discovery.OUTPUT_DIR
SKIP_PARTS = {
    "node_modules",
    ".git",
    "archive",
    "repomix",
    "output",
    "__pycache__",
    "bin",
    "obj",
}
SKIP_FILES = {"CHANGELOG.md", "repo-index.json"}


def setUpModule() -> None:
    """Remove compiler output from generated workspaces before repository checks.

    The generated C# projects are intentionally buildable in place. A local
    `dotnet build` therefore creates SDK-owned `obj/` and `bin/` trees beside
    the generated sources. Those files are not generator output and must not
    participate in source, namespace, or checksum assertions.
    """
    for sample_output in OUTPUT.iterdir() if OUTPUT.is_dir() else ():
        if not sample_output.is_dir():
            continue
        for path in sorted(sample_output.rglob("*"), reverse=True):
            if path.is_dir() and path.name in contract_sample.BUILD_DIRS:
                shutil.rmtree(path, ignore_errors=False)


TEXT = {
    ".py",
    ".md",
    ".yml",
    ".yaml",
    ".json",
    ".sh",
    ".ps1",
    ".cs",
    ".csproj",
    ".java",
    ".xml",
    ".props",
    ".toml",
    ".txt",
    ".slnx",
}
# Paths that no longer exist: the layout moved, and a file that still names them is broken.
RETIRED = [
    "codegen/apps-output",
    "codegen/apps/",
    "samples/platform-examples",
    "src/platform/examples",
    "codegen/definitions/",
    "codegen/samples/",
    "definitions/supply-chain/",
    "supply-chain/database/",
]


def files(output: Path) -> dict[str, bytes]:
    return {
        p.relative_to(output).as_posix(): p.read_bytes()
        for p in sorted(output.rglob("*"))
        if p.is_file()
    }


class EverySample(unittest.TestCase):
    def test_the_repository_ships_a_manifest_with_a_description_for_every_sample(
        self,
    ) -> None:
        for s in SAMPLES:
            with self.subTest(s.name):
                self.assertTrue(
                    (s.path / discovery.MANIFEST).is_file(),
                    f"{s.name} has no {discovery.MANIFEST}",
                )
                self.assertTrue(s.description, f"{s.name}: description is empty")

    def test_every_sample_has_exactly_the_uniform_layout(self) -> None:
        for s in SAMPLES:
            with self.subTest(s.name):
                self.assertEqual([], discovery.problems(s.path))
                self.assertLessEqual(
                    {p.name for p in s.path.iterdir()}, discovery.ALLOWED_ENTRIES
                )

    def test_every_folder_under_codegen_input_is_a_sample(self) -> None:
        self.assertEqual(
            [],
            sorted(
                p.name
                for p in (ROOT / "codegen" / "input").iterdir()
                if p.is_dir() and not (p / "definitions").is_dir()
            ),
        )

    def test_every_mirror_is_a_project_folder_and_not_generator_code(self) -> None:
        for s in SAMPLES:
            for mirror in s.mirrors:
                with self.subTest(f"{s.name}:{mirror}"):
                    self.assertTrue(
                        (ROOT / mirror).exists(), f"{mirror} does not exist"
                    )
                    self.assertFalse(
                        mirror.startswith("codegen/"),
                        "a mirror is a project that consumes the sample, not generator code",
                    )

    def test_names_are_unique_case_insensitively_and_contract_namespaces_do_not_collide(
        self,
    ) -> None:
        self.assertEqual(len(SAMPLES), len({s.name.casefold() for s in SAMPLES}))
        spaces = [discovery.namespace_of(s.name).casefold() for s in CONTRACTS]
        self.assertEqual(len(spaces), len(set(spaces)))

    def test_contract_sample_names_make_valid_csharp_and_java_identifiers(self) -> None:
        for s in CONTRACTS:
            with self.subTest(s.name):
                namespace = discovery.namespace_of(s.name)
                self.assertRegex(namespace, r"^[A-Za-z_][A-Za-z0-9_]*$")
                self.assertNotIn(namespace.lower().lstrip("_"), gen.JAVA_WORDS)

    def test_no_sample_input_contains_generated_output(self) -> None:
        for s in SAMPLES:
            for path in s.definitions.rglob("*"):
                with self.subTest(path.relative_to(ROOT).as_posix()):
                    self.assertNotIn(path.name, discovery.GENERATED_NAMES)
                    self.assertFalse(path.name.endswith(discovery.GENERATED_SUFFIXES))

    def test_every_sample_yaml_parses(self) -> None:
        for s in SAMPLES:
            for path in sorted(s.path.rglob("*.y*ml")):
                with self.subTest(path.relative_to(ROOT).as_posix()):
                    list(yaml.safe_load_all(path.read_text(encoding="utf-8")))

    def test_every_sample_has_output_and_every_output_has_a_sample(self) -> None:
        self.assertEqual(
            {s.name for s in SAMPLES},
            {p.name for p in OUTPUT.iterdir() if p.is_dir() and discovery.has_files(p)},
            "run: python codegen/generate.py (or delete the output of a removed sample)",
        )

    def test_sha256sums_lists_every_file_of_the_output_with_the_right_hash_and_nothing_else(
        self,
    ) -> None:
        for s in SAMPLES:
            with self.subTest(s.name):
                out = OUTPUT / s.name
                listed = {}
                for line in (out / sums.NAME).read_text(encoding="utf-8").splitlines():
                    digest, _, relative = line.partition("  ")
                    listed[relative] = digest
                on_disk = {k: v for k, v in files(out).items() if k != sums.NAME}
                self.assertEqual(
                    sorted(on_disk),
                    sorted(listed),
                    "SHA256SUMS and the folder disagree",
                )
                for relative, data in on_disk.items():
                    self.assertEqual(
                        hashlib.sha256(sums.norm(data)).hexdigest(),
                        listed[relative],
                        relative,
                    )
                self.assertEqual(sorted(listed), list(listed), "lines are sorted")

    def test_no_generated_tree_contains_build_products_or_caches(self) -> None:
        for path in OUTPUT.rglob("*"):
            self.assertFalse(
                {"bin", "obj", "classes", "__pycache__"}
                & set(path.relative_to(OUTPUT).parts),
                path.as_posix(),
            )

    def test_no_file_in_the_repository_still_names_a_retired_path(self) -> None:
        offenders = []
        for p in ROOT.rglob("*"):
            if (
                not p.is_file()
                or SKIP_PARTS & set(p.relative_to(ROOT).parts)
                or p.name in SKIP_FILES
                or p.suffix not in TEXT
            ):
                continue
            if p.name in {Path(__file__).name, "test_discovery.py", "discovery.py"}:
                continue  # this list, and the error message that tells people where apps/ went
            try:
                text = p.read_text(encoding="utf-8")
            except UnicodeDecodeError:
                continue
            offenders += [
                f"{p.relative_to(ROOT).as_posix()}: {old}"
                for old in RETIRED
                if old in text
            ]
        self.assertEqual([], offenders)


class ContractSamples(unittest.TestCase):
    def test_every_sample_writes_the_same_skeleton(self) -> None:
        for s in CONTRACTS:
            with self.subTest(s.name):
                have = set(files(OUTPUT / s.name))
                package = discovery.namespace_of(s.name).lower().lstrip("_")
                for required in (
                    "csharp/Contracts.g.cs",
                    "csharp/Catalog.g.cs",
                    "csharp/Generated.csproj",
                    f"java/{package}/generated/Contracts.java",
                    f"java/{package}/generated/Catalog.java",
                    "platform/manifest.v1.json",
                    sums.NAME,
                ):
                    self.assertIn(required, have)

    def test_every_generated_source_starts_with_the_auto_generated_header(self) -> None:
        for s in CONTRACTS:
            for relative, data in files(OUTPUT / s.name).items():
                if relative.endswith((".g.cs", ".java")):
                    with self.subTest(f"{s.name}/{relative}"):
                        self.assertTrue(
                            data.decode("utf-8").startswith(gen.HEADER),
                            "a generated source must say so",
                        )

    def test_namespaces_and_packages_match_the_sample_name(self) -> None:
        for s in CONTRACTS:
            with self.subTest(s.name):
                namespace = discovery.namespace_of(s.name)
                package = namespace.lower().lstrip("_")
                for relative, data in files(OUTPUT / s.name).items():
                    if relative.startswith("targets/"):
                        continue  # takes the namespace of the project that consumes it
                    text = data.decode("utf-8", "replace")
                    if relative.endswith(".g.cs"):
                        self.assertRegex(
                            text, rf"namespace {namespace}\.Generated", relative
                        )
                    elif relative.endswith(".java"):
                        self.assertRegex(
                            text, rf"package {package}\.generated", relative
                        )
                        self.assertTrue(
                            relative.startswith(f"java/{package}/generated/")
                            or relative == "tests/java/ScenarioTests.java",
                            relative,
                        )

    def test_csharp_and_java_describe_the_same_entities(self) -> None:
        for s in CONTRACTS:
            with self.subTest(s.name):
                out = files(OUTPUT / s.name)
                cs = {
                    Path(k).name[: -len(".g.cs")]
                    for k in out
                    if "/Entities/" in k and k.endswith(".g.cs")
                }
                java = {
                    Path(k).stem
                    for k in out
                    if "/entities/" in k and k.endswith(".java")
                }
                self.assertEqual(cs, java)

    def test_no_two_generated_files_differ_only_by_case(self) -> None:
        for s in CONTRACTS:
            with self.subTest(s.name):
                paths = list(files(OUTPUT / s.name))
                self.assertEqual(
                    len(paths),
                    len({p.casefold() for p in paths}),
                    "case-insensitive file name collision",
                )

    def test_evidence_types_come_in_request_result_pairs(self) -> None:
        for s in CONTRACTS:
            names = [Path(k).name for k in files(OUTPUT / s.name) if "/Evidence/" in k]
            requests = {
                n[: -len("Request.g.cs")] for n in names if n.endswith("Request.g.cs")
            }
            results = {
                n[: -len("Result.g.cs")] for n in names if n.endswith("Result.g.cs")
            }
            with self.subTest(s.name):
                self.assertEqual(requests, results)

    def test_platform_manifest_fingerprint_matches_the_catalog_constant(self) -> None:
        for s in CONTRACTS:
            with self.subTest(s.name):
                out = files(OUTPUT / s.name)
                fingerprint = json.loads(out["platform/manifest.v1.json"])[
                    "fingerprint"
                ]
                self.assertIn(fingerprint, out["csharp/Catalog.g.cs"].decode("utf-8"))

    def test_platform_json_is_canonical_and_free_of_timestamps_and_absolute_paths(
        self,
    ) -> None:
        for s in CONTRACTS:
            for relative, data in files(OUTPUT / s.name).items():
                if relative.startswith("platform/"):
                    text = data.decode("utf-8")
                    with self.subTest(f"{s.name}/{relative}"):
                        json.loads(text)
                        self.assertNotRegex(text, r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}")
                        self.assertNotIn(str(ROOT), text)
                        self.assertNotIn("\r", text)

    def test_generation_is_deterministic_and_matches_the_committed_output(self) -> None:
        from foundgine_codegen import contract_sample  # noqa: PLC0415

        for s in CONTRACTS:
            with self.subTest(s.name):
                first = contract_sample.files(s)
                self.assertEqual(first, contract_sample.files(s))
                self.assertEqual(
                    [],
                    contract_sample.stale(OUTPUT / s.name, first),
                    "output is stale; run python codegen/generate.py",
                )

    def test_declared_roots_and_v1_models_exist(self) -> None:
        for s in CONTRACTS:
            for relative in s.roots:
                self.assertTrue((s.definitions / relative).is_file(), relative)
            for relative in s.v1_models:
                self.assertTrue((ROOT / relative).is_file(), relative)


class FederationSamples(unittest.TestCase):
    def plan(self, s) -> dict:
        return json.loads(
            (OUTPUT / s.name / "sync" / "sync-plan.v1.json").read_text(encoding="utf-8")
        )

    def test_every_service_has_a_migration_and_every_outbox_has_a_connector(
        self,
    ) -> None:
        for s in FEDERATION:
            out = OUTPUT / s.name / "sync"
            for service in self.plan(s)["services"]:
                with self.subTest(f"{s.name}/{service['id']}"):
                    self.assertTrue(
                        list((out / "db" / service["id"]).glob("V1__*.sql"))
                    )
                    if service["outbox"]:
                        self.assertTrue(
                            (
                                out / "debezium" / f"{service['id']}-outbox.json"
                            ).is_file()
                        )
                        self.assertIn(
                            service["outbox"]["table"],
                            next(
                                (out / "db" / service["id"]).glob("V1__*.sql")
                            ).read_text(encoding="utf-8"),
                        )

    def test_migrations_are_numbered_without_gaps_and_have_no_timestamps(self) -> None:
        for s in FEDERATION:
            for folder in sorted((OUTPUT / s.name / "sync" / "db").iterdir()):
                versions = sorted(
                    int(re.match(r"V(\d+)__", p.name).group(1))
                    for p in folder.glob("V*.sql")
                )
                with self.subTest(f"{s.name}/{folder.name}"):
                    self.assertEqual(list(range(1, len(versions) + 1)), versions)
                    for p in folder.glob("V*.sql"):
                        self.assertNotRegex(
                            p.read_text(encoding="utf-8"),
                            r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}",
                        )

    def test_every_consumed_topic_is_created_and_topic_names_are_unique(self) -> None:
        for s in FEDERATION:
            topics = json.loads(
                (OUTPUT / s.name / "sync" / "kafka" / "topics.v1.json").read_text(
                    encoding="utf-8"
                )
            )
            created = {t["name"] for t in topics["topics"]}
            with self.subTest(s.name):
                for group in topics["consumerGroups"]:
                    self.assertLessEqual(set(group["topics"]), created, group["group"])
                self.assertEqual(
                    len(topics["topics"]), len(created), "topic names are unique"
                )

    def test_the_sync_plan_fingerprint_is_the_one_in_every_artifact(self) -> None:
        for s in FEDERATION:
            fingerprint = self.plan(s)["fingerprint"]
            topics = json.loads(
                (OUTPUT / s.name / "sync/kafka/topics.v1.json").read_text(
                    encoding="utf-8"
                )
            )
            mutations = json.loads(
                (OUTPUT / s.name / "sync/mutation-plan.v1.json").read_text(
                    encoding="utf-8"
                )
            )
            with self.subTest(s.name):
                self.assertEqual(fingerprint, topics["fingerprint"])
                self.assertEqual(fingerprint, mutations["syncPlanFingerprint"])
                self.assertEqual(s.name, mutations["federation"])

    def test_every_service_has_a_generated_project_in_the_language_of_its_host(
        self,
    ) -> None:
        for s in FEDERATION:
            enterprise = yaml.safe_load(
                (s.definitions / "integration" / "enterprise.yaml").read_text(
                    encoding="utf-8"
                )
            )
            languages = {d["host"] for d in enterprise["domains"]}
            for language in languages:
                with self.subTest(f"{s.name}/{language}"):
                    self.assertTrue((OUTPUT / s.name / language).is_dir())
            for service in self.plan(s)["services"]:
                with self.subTest(f"{s.name}/{service['id']}"):
                    self.assertTrue(
                        any(
                            (
                                OUTPUT / s.name / language / "services" / service["id"]
                            ).is_dir()
                            for language in languages
                        )
                    )

    def test_the_hosts_read_a_verbatim_copy_of_the_definitions(self) -> None:
        for s in FEDERATION:
            copy = OUTPUT / s.name / "definitions"
            for path in sorted(s.definitions.rglob("*")):
                if path.is_file():
                    with self.subTest(
                        f"{s.name}/{path.relative_to(s.definitions).as_posix()}"
                    ):
                        self.assertEqual(
                            path.read_bytes().replace(b"\r\n", b"\n"),
                            (copy / path.relative_to(s.definitions))
                            .read_bytes()
                            .replace(b"\r\n", b"\n"),
                        )

    def test_no_generated_file_names_another_sample(self) -> None:
        others = {s.name for s in SAMPLES}
        for s in FEDERATION:
            for relative, data in files(OUTPUT / s.name).items():
                if relative.startswith("definitions/") or not relative.endswith(
                    (".cs", ".java", ".sql", ".json", ".sh", ".yml")
                ):
                    continue
                text = data.decode("utf-8", "replace")
                for other in others - {s.name}:
                    if other[
                        :1
                    ].isupper():  # federation names are distinctive; contract names like `shop` are common words
                        with self.subTest(f"{s.name}/{relative}/{other}"):
                            self.assertNotIn(other, text)

    def test_scenarios_only_name_workflows_the_federation_declares(self) -> None:
        for s in FEDERATION:
            path = s.definitions / "Scenarios.yml"
            if not path.is_file():
                continue
            declared = {
                w["name"]
                for w in yaml.safe_load(
                    (s.definitions / "federation.yaml").read_text(encoding="utf-8")
                )["extensions"]["foundgine.federation"]["workflows"]
            }
            for scenario in yaml.safe_load(path.read_text(encoding="utf-8"))[
                "scenarios"
            ]:
                with self.subTest(f"{s.name}/{scenario['id']}"):
                    self.assertIn(
                        scenario.get("workflow", sorted(declared)[0]), declared
                    )

    def test_scenarios_only_expect_capabilities_and_domains_that_exist(self) -> None:
        for s in FEDERATION:
            path = s.definitions / "Scenarios.yml"
            if not path.is_file():
                continue
            enterprise = yaml.safe_load(
                (s.definitions / "integration" / "enterprise.yaml").read_text(
                    encoding="utf-8"
                )
            )
            domains = {
                d["name"]: yaml.safe_load(
                    (s.definitions / d["path"] / "domain.yaml").read_text(
                        encoding="utf-8"
                    )
                )
                for d in enterprise["domains"]
            }
            capabilities = {
                f"{n}.{c['name']}"
                for n, dom in domains.items()
                for c in dom.get("capabilities", [])
            }
            for scenario in yaml.safe_load(path.read_text(encoding="utf-8"))[
                "scenarios"
            ]:
                expect = scenario.get("expect", {})
                with self.subTest(f"{s.name}/{scenario['id']}"):
                    self.assertLessEqual(set(expect.get("domains", [])), set(domains))
                    self.assertLessEqual(set(expect.get("options", [])), capabilities)


if __name__ == "__main__":
    unittest.main()
