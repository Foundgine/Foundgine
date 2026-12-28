"""foundgine-codegen: one setup in, a whole solution out, the same from the repository and from the built package."""

import json, pathlib, shutil, subprocess, sys, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "codegen"))
from foundgine_codegen.solution import SolutionError, generate_solution, read_setup  # noqa: E402

SPEC_YAML = ROOT / "docs-site" / "assets" / "spec-yaml.js"
FORM = {
    "name": "Shop",
    "domain": "sales",
    "entities": "Customer (aka client): name*, email (personal)\nOrder: total, placedOn:date, status",
    "relationships": "Customer has many Orders",
    "intents": "Review customer orders\nUpdate order status",
}
STACKS = {
    ".NET 10": ("csharp",),
    "Java 27": ("java",),
    "Both .NET and Java": ("csharp", "java"),
}


def setup(**extra):
    script = "const y=require(process.argv[1]);console.log(JSON.stringify(y.build(JSON.parse(process.argv[2])).files))"
    done = subprocess.run(
        ["node", "-e", script, str(SPEC_YAML), json.dumps(FORM | extra)],
        capture_output=True,
        text=True,
        check=True,
    )
    return json.loads(done.stdout)


@unittest.skipUnless(shutil.which("node"), "node is not installed")
class Solutions(unittest.TestCase):
    def test_output_follows_the_chosen_stack(self):
        for stack, languages in STACKS.items():
            with self.subTest(stack):
                solution = generate_solution(setup(stack=stack))
                self.assertEqual(solution.languages, languages)
                self.assertEqual(
                    "dotnet/Shop.slnx" in solution.files, "csharp" in languages
                )
                for language in ("csharp", "java"):
                    for folder in (
                        f"generated/{language}/",
                        f"generated/tests/{language}/",
                    ):
                        self.assertEqual(
                            any(p.startswith(folder) for p in solution.files),
                            language in languages,
                            folder,
                        )
                self.assertIn("generated/SHA256SUMS", solution.files)

    def test_deterministic_and_without_machine_paths(self):
        spec = setup(stack="Both .NET and Java")
        first = generate_solution(spec)
        self.assertEqual(first.files, generate_solution(spec).files)
        for path, data in first.files.items():
            self.assertNotIn(tempfile.gettempdir().encode() + b"/", data, path)

    def test_a_written_solution_is_a_setup_again(self):
        first = generate_solution(setup(stack="Both .NET and Java"))
        with tempfile.TemporaryDirectory() as tmp:
            folder = first.write(pathlib.Path(tmp) / "shop")
            self.assertEqual(generate_solution(read_setup(folder)).files, first.files)
            with self.assertRaises(SolutionError):
                first.write(folder)

    def test_bad_setups_are_reported(self):
        good = setup(stack=".NET 10")
        for label, spec in {
            "no root": {"foundgine.yaml": good["foundgine.yaml"]},
            "traversal": good | {"definitions/../../x.yaml": "a: 1"},
            "bad yaml": good | {"definitions/foundgine.root.yaml": "include: ["},
        }.items():
            with self.subTest(label), self.assertRaises(SolutionError):
                generate_solution(spec)

    def test_built_package_generates_the_same_solution(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            wheels = sorted(
                (ROOT / "codegen" / "package" / "dist").glob("foundgine_codegen-*.whl")
            )
            if not wheels:
                self.skipTest(
                    "built wheel is exercised by the Python package-build workflow"
                )
            shutil.unpack_archive(wheels[-1], tmp / "site", "zip")
            spec = setup(stack="Both .NET and Java")
            (tmp / "spec.json").write_text(json.dumps(spec))
            code = (
                "import sys,json;sys.path.insert(0,sys.argv[1]);from foundgine_codegen.solution import generate_solution_json;"
                "print(generate_solution_json(open(sys.argv[2]).read()))"
            )
            done = subprocess.run(
                [
                    sys.executable,
                    "-I",
                    "-c",
                    code,
                    str(tmp / "site"),
                    str(tmp / "spec.json"),
                ],
                capture_output=True,
                text=True,
                cwd=tmp,
            )
            self.assertEqual(done.returncode, 0, done.stderr)
            self.assertEqual(
                json.loads(done.stdout)["files"],
                {p: d.decode() for p, d in generate_solution(spec).files.items()},
            )


if __name__ == "__main__":
    unittest.main()
