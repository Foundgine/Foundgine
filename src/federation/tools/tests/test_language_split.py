"""Each service is generated only in the language its domain `host:` declares in enterprise.yaml; entry points keep their using/import lines."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / "src/federation/tools"))
import generate_csharp as cs  # noqa: E402
import generate_java as jv  # noqa: E402

CATALOGS = ROOT / "codegen/output/Customer360/catalogs"


def model(hosts: dict[str, str | None], enterprise_extra: dict | None = None) -> dict:
    """The real model with the domain hosts replaced, as if enterprise.yaml said so."""
    m = cs.build_model()
    for svc in m["services"]:
        svc["host"] = hosts.get(svc["domain"])
    cs.resolve_service_languages(m["services"], enterprise_extra or {})
    return m


def service_dirs(files: dict[str, str]) -> set[str]:
    return {p.split("/")[1] for p in files if p.startswith("services/")}


class LanguageSplitTests(unittest.TestCase):
    def test_mixed_hosts_generate_each_service_once(self) -> None:
        m = model(
            {"crm": "csharp", "finance": "java", "commerce": "java", "support": "java"},
            {"serviceHosts": {"customer-health-api": "java"}},
        )
        languages = cs.select_languages(m, None)
        self.assertEqual(["csharp", "java"], languages)
        self.assertEqual({"crm-api"}, service_dirs(cs.build_files(CATALOGS, m)))
        self.assertEqual(
            {"finance-api", "commerce-api", "support-api", "customer-health-api"},
            service_dirs(jv.build_files(CATALOGS, m, "Customer360")),
        )

    def test_all_java_hosts_generate_no_csharp(self) -> None:
        m = model(
            {"crm": "java", "finance": "java", "commerce": "java", "support": "java"}
        )
        self.assertEqual(["java"], cs.select_languages(m, None))
        with self.assertRaises(cs.GenerationError):
            cs.build_files(CATALOGS, m)
        self.assertEqual(
            5, len(service_dirs(jv.build_files(CATALOGS, m, "Customer360")))
        )

    def test_all_csharp_hosts_generate_no_java(self) -> None:
        m = model(
            {
                "crm": "csharp",
                "finance": "C#",
                "commerce": "csharp",
                "support": "csharp",
            }
        )
        self.assertEqual(["csharp"], cs.select_languages(m, None))
        with self.assertRaises(cs.GenerationError):
            jv.build_files(CATALOGS, m, "Customer360")

    def test_worker_following_owners_of_different_languages_needs_a_declared_host(
        self,
    ) -> None:
        with self.assertRaises(cs.GenerationError):
            model(
                {
                    "crm": "csharp",
                    "finance": "java",
                    "commerce": "java",
                    "support": "java",
                }
            )

    def test_worker_follows_owners_sharing_one_language(self) -> None:
        m = model(
            {"crm": "java", "finance": "java", "commerce": "java", "support": "java"}
        )
        self.assertEqual({"java"}, {s["language"] for s in m["services"]})

    def test_only_an_explicit_both_emits_a_service_twice(self) -> None:
        m = model(
            {"crm": "csharp", "finance": "java", "commerce": "java", "support": "java"},
            {"serviceHosts": {"customer-health-api": "java"}},
        )
        cs.select_languages(m, "both")
        self.assertEqual(
            service_dirs(cs.build_files(CATALOGS, m)),
            service_dirs(jv.build_files(CATALOGS, m, "Customer360")),
        )

    def test_unknown_service_host_is_rejected(self) -> None:
        with self.assertRaises(cs.GenerationError):
            model(
                {
                    "crm": "java",
                    "finance": "java",
                    "commerce": "java",
                    "support": "java",
                },
                {"serviceHosts": {"ghost-api": "java"}},
            )
        with self.assertRaises(cs.GenerationError):
            model(
                {
                    "crm": "ruby",
                    "finance": "java",
                    "commerce": "java",
                    "support": "java",
                }
            )


class ImportCompletionTests(unittest.TestCase):
    def test_java_main_gets_the_imports_it_is_missing(self) -> None:
        index = jv.java_type_index([jv.SRC, jv.STITCHING])
        source = (
            "package com.foundgine.federation.services.x;\n\nimport java.util.List;\n\npublic final class Main {\n"
            '    void f() { var a = new ArrayList<String>(List.of("x")); StitchingWorker.run(null, "x", List.of(), GeneratedPaths.syncPlan(), GeneratedPaths.definitions()); }\n'
            '    String s = "FederationCli"; // Files\n}\n'
        )
        fixed = jv.ensure_imports(source, index)
        for line in (
            "import java.util.ArrayList;",
            "import com.foundgine.federation.stitching.StitchingWorker;",
            "import com.foundgine.federation.GeneratedPaths;",
        ):
            self.assertIn(line, fixed)
        self.assertNotIn(
            "import com.foundgine.federation.FederationCli;", fixed
        )  # only in a string
        self.assertEqual(fixed, jv.ensure_imports(fixed, index))  # idempotent

    def test_csharp_program_gets_the_usings_it_is_missing(self) -> None:
        index = cs.generic_type_index()
        code = 'using System.Text.Json;\n\n// SyncPlan in a comment only\nvar c = new NpgsqlConnection("x");\nvar p = SyncPlan.Load(GeneratedPaths.SyncPlan());\n'
        fixed = cs.ensure_usings(code, index)
        for line in (
            "using Npgsql;",
            "using Foundgine.Federation.Sync;",
            "using Foundgine.Federation;",
            "using System.Text.Json;",
        ):
            self.assertIn(line, fixed)
        self.assertEqual(fixed, cs.ensure_usings(fixed, index))

    def test_generic_csharp_worker_sources_need_no_extra_usings(self) -> None:
        index = cs.generic_type_index()
        for name, text in cs.sources("Foundgine.Federation.Stitching").items():
            self.assertEqual(text, cs.ensure_usings(text, index), name)


class GeneratedProjectShapeTests(unittest.TestCase):
    def test_every_generated_java_pom_is_well_formed_maven(self) -> None:
        import xml.dom.minidom as minidom

        m = model(
            {"crm": "java", "finance": "java", "commerce": "java", "support": "java"}
        )
        cs.select_languages(m, None)
        poms = {
            k: v
            for k, v in jv.build_files(CATALOGS, m, "Customer360").items()
            if k.endswith("pom.xml")
        }
        self.assertEqual(7, len(poms))
        for name, text in poms.items():
            minidom.parseString(text)
            self.assertNotIn(
                "<n>", text, name
            )  # Maven has no <n> element; the project name is <name>
            self.assertIn("<name>", text, name)

    def test_worker_workflow_is_pinned_to_the_temporal_class(self) -> None:
        m = model({"crm": "csharp", "finance": "csharp", "support": "csharp"})
        cs.select_languages(m, None)
        text = cs.build_files(CATALOGS, m)[
            "services/customer-health-api/StitchingWorkflow.cs"
        ]
        self.assertIn("using Workflow = Temporalio.Workflows.Workflow;", text)
        self.assertLess(
            text.index("namespace Foundgine.Federation.Stitching;"),
            text.index("using Workflow ="),
        )


class ContractTestGenerationTests(unittest.TestCase):
    MIXED = (
        {"crm": "csharp", "finance": "java", "support": "csharp"},
        {"serviceHosts": {"customer-health-api": "csharp"}},
    )

    def test_each_solution_tests_only_its_own_services(self) -> None:
        m = model(*self.MIXED)
        cs.select_languages(m, None)
        csharp = cs.build_files(CATALOGS, m)[
            "shared/Foundgine.Federation.Tests/ServiceContractTests.cs"
        ]
        java = jv.build_files(CATALOGS, m, "Customer360")[
            "shared/customer360-federation/src/test/java/com/foundgine/federation/ServiceContractTest.java"
        ]
        for sid in ("crm-api", "support-api", "customer-health-api"):
            self.assertIn(f'"{sid}"', csharp)
            self.assertNotIn(f'"{sid}"', java)
        self.assertIn('"finance-api"', java)
        self.assertNotIn('"finance-api"', csharp)

    def test_both_languages_assert_the_same_contract(self) -> None:
        m = model(*self.MIXED)
        cs.select_languages(m, "both")
        csharp = cs.build_files(CATALOGS, m)
        java = jv.build_files(CATALOGS, m, "Customer360")
        cs_test = csharp["shared/Foundgine.Federation.Tests/ServiceContractTests.cs"]
        java_test = java[
            "shared/customer360-federation/src/test/java/com/foundgine/federation/ServiceContractTest.java"
        ]
        for needle in (
            '"customer-health-api"',
            '"crm-postgres"',
            '"foundgine.api.crm-api.events"',
            '"crm-api|Customer@v1"',
            "4811",
        ):
            self.assertIn(needle, cs_test)
            self.assertIn(needle, java_test)
        self.assertIn(
            "shared/Foundgine.Federation.Tests/Foundgine.Federation.Tests.csproj",
            csharp["Customer360.slnx"],
        )
        self.assertIn(
            "<artifactId>junit-jupiter</artifactId>",
            java["shared/customer360-federation/pom.xml"],
        )


if __name__ == "__main__":
    unittest.main()
