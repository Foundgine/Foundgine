from pathlib import Path
import re
import unittest

REPOSITORY = Path(__file__).resolve().parents[5]
BENCHMARK = REPOSITORY / "src" / "csharp" / "benchmarks" / "CoffeeBeanery.Performance"


class PerformanceSmokeContractTests(unittest.TestCase):
    def test_small_fixtures_are_seeded_instead_of_crashing(self):
        # Regression: the seeder threw for fewer than 1000 customers while the CI smoke test seeds 1, so the
        # database container died with exit 139 (an unhandled .NET exception in the container's first process).
        source = (BENCHMARK / "CoffeeBeanery.Database" / "Program.cs").read_text(
            encoding="utf-8-sig"
        )
        self.assertIn("if (seed is null || customers < MinRows)", source)
        self.assertNotIn("COFFEEBEANERY_CUSTOMERS must be at least", source)

    def test_workflow_only_uses_services_that_the_compose_file_defines(self):
        compose = (BENCHMARK / "docker-compose.benchmark.yml").read_text(
            encoding="utf-8-sig"
        )
        services = set(
            re.findall(
                r"^  ([a-z][a-z0-9-]*):", compose.split("\nvolumes:")[0], re.MULTILINE
            )
        )
        workflow = (
            REPOSITORY / ".github" / "workflows" / "csharp-build.yml"
        ).read_text(encoding="utf-8-sig")
        job = workflow.split("  benchmark-build-hotchocolate:")[1].split(
            "  benchmark-build-foundgine:"
        )[0]
        run = re.search(
            r"run --rm --no-deps \\\n(?:\s+-e [^\n]*\\\n)+\s+([a-z0-9-]+)", job
        )
        self.assertIsNotNone(run)
        self.assertIn(run.group(1), services)


if __name__ == "__main__":
    unittest.main()
