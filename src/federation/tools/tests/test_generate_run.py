"""The generated run/ folder: host ports are disjoint between sets, every owner port and topic of the plan is wired."""

import json
import pathlib
import re
import sys
import unittest

TOOLS = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS.parents[2] / "codegen"))
import definition_sets  # noqa: E402
import generate_run  # noqa: E402

ROOT = TOOLS.parents[2]


def run_files(name: str) -> dict[str, str]:
    return generate_run.build_files(
        definition_sets.locate(name), ROOT / "codegen" / "output" / name
    )


class GenerateRunTest(unittest.TestCase):
    def setUp(self) -> None:
        self.sets = [p.parent.name for p in definition_sets.discover()]
        self.files = {n: run_files(n) for n in self.sets}

    def test_host_ports_are_disjoint_between_sets(self) -> None:
        seen: dict[str, str] = {}
        for name, files in self.files.items():
            ports = re.findall(r'"(\d+):\d+"', files["docker-compose.yml"])
            for port in ports:
                self.assertNotIn(
                    port,
                    seen,
                    f"{name} and {seen.get(port)} both publish host port {port}",
                )
                seen[port] = name

    def test_every_topic_of_the_plan_is_created(self) -> None:
        for name, files in self.files.items():
            topics = json.loads(
                (
                    ROOT / "codegen/output" / name / "sync/kafka/topics.v1.json"
                ).read_text(encoding="utf-8")
            )["topics"]
            for topic in topics:
                self.assertIn(f"create {topic['name']} ", files["up.sh"])

    def test_every_service_database_has_a_variable_and_a_database(self) -> None:
        for name, files in self.files.items():
            plan = json.loads(
                (ROOT / "codegen/output" / name / "sync/sync-plan.v1.json").read_text(
                    encoding="utf-8"
                )
            )
            for service in plan["services"]:
                self.assertIn(
                    service["database"]["environment"] + ":=", files["env.sh"]
                )
                self.assertIn(
                    f"CREATE DATABASE {generate_run.db_name(service['database']['asset'])};",
                    files["postgres-init.sql"],
                )

    def test_owners_start_and_open_before_the_worker(self) -> None:
        for name, files in self.files.items():
            up = files["up.sh"]
            owner = up.index("start ")  # first started service is an owner
            self.assertLess(
                up.index("wait_port 4", owner), up.index("worker --temporal"), name
            )


if __name__ == "__main__":
    unittest.main()
