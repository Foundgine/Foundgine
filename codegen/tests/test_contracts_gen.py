"""App generator -> YAML -> typed C#/Java. Compile and Node tests are skipped when the tool is not installed."""

import contextlib, io, json, pathlib, re, shutil, subprocess, sys, tempfile, unittest, zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "codegen"), str(ROOT / "tools")]
from foundgine_codegen import contract_sample, discovery  # noqa: E402
from foundgine_codegen import contracts_gen as gen  # noqa: E402
from foundgine_platform.contracts import SCHEMA_BY_KIND  # noqa: E402
import foundgine_init  # noqa: E402

SAMPLES = ROOT / "codegen" / "input"
FORM = {
    "name": "Shop",
    "stack": "Both .NET and Java",
    "domain": "sales",
    "entities": "Customer: name, email (personal)\nOrder: total, placedOn:date, status",
    "relationships": "Customer has many Orders",
    "intents": "Review customer orders\nUpdate order status",
}


def from_app_generator(folder: pathlib.Path) -> None:
    script = (
        "const fs=require('fs'),path=require('path');const s=require(process.argv[1]);"
        "const m=s.build(JSON.parse(process.argv[2]));const out=process.argv[3];"
        "for(const [p,t] of Object.entries(m.files)){const f=path.join(out,p);"
        "fs.mkdirSync(path.dirname(f),{recursive:true});fs.writeFileSync(f,t)}"
        "fs.writeFileSync(out+'.zip',s.zip(m.files));"
    )
    subprocess.run(
        [
            "node",
            "-e",
            script,
            str(ROOT / "docs-site" / "assets" / "spec-yaml.js"),
            json.dumps(FORM),
            str(folder),
        ],
        check=True,
    )


def compile_output(test, files, folder: pathlib.Path) -> None:
    for relative, data in files.items():
        (folder / relative).parent.mkdir(parents=True, exist_ok=True)
        (folder / relative).write_bytes(data)
    if shutil.which("javac"):
        sources = [str(p) for p in (folder / "java").rglob("*.java")]
        result = subprocess.run(
            ["javac", "-d", str(folder / "classes"), *sources],
            capture_output=True,
            text=True,
        )
        test.assertEqual(result.returncode, 0, result.stderr[-3000:])
    if shutil.which("dotnet"):
        result = subprocess.run(
            [
                "dotnet",
                "build",
                str(folder / "csharp" / "Generated.csproj"),
                "--nologo",
                "-v",
                "q",
            ],
            capture_output=True,
            text=True,
        )
        test.assertEqual(result.returncode, 0, result.stdout[-3000:])


def run_contract_tests(test, folder: pathlib.Path) -> None:
    if shutil.which("javac") and shutil.which("java"):
        sources = [
            str(p) for d in ("java", "tests/java") for p in (folder / d).rglob("*.java")
        ]
        runner = (folder / "tests" / "java" / "ScenarioTests.java").read_text(
            encoding="utf-8"
        )
        main = re.search(r"(?m)^package ([\w.]+);", runner).group(1) + ".ScenarioTests"
        for command in (
            ["javac", "-d", str(folder / "classes"), *sources],
            ["java", "-cp", str(folder / "classes"), main],
        ):
            result = subprocess.run(command, capture_output=True, text=True)
            test.assertEqual(result.returncode, 0, result.stderr[-3000:])
    if shutil.which("dotnet"):
        result = subprocess.run(
            ["dotnet", "run", "--project", str(folder / "tests" / "csharp")],
            capture_output=True,
            text=True,
        )
        test.assertEqual(result.returncode, 0, (result.stdout + result.stderr)[-3000:])


class Contracts(unittest.TestCase):
    def test_schema_mirror_is_current(self):
        self.assertEqual(
            gen.schema_drift(), [], "run: python codegen/generate_contracts.py"
        )

    def test_every_schema_concept_and_kind_has_a_type(self):
        types = gen.Types()
        concepts = {
            p.name.split(".")[0] for p in gen.CODEGEN_SCHEMAS.rglob("*.schema.json")
        } - {"common"}
        self.assertEqual(set(types.roots), {gen.pascal(c) for c in concepts})
        self.assertEqual(set(SCHEMA_BY_KIND), set(types.roots) - gen.DERIVED)

    def test_every_contract_sample_is_deterministic_and_compiles(self):
        for sample in discovery.discover(kind=discovery.CONTRACTS):
            with self.subTest(sample.name), tempfile.TemporaryDirectory() as tmp:
                files = contract_sample.files(sample)
                self.assertEqual(files, contract_sample.files(sample))
                compile_output(self, files, pathlib.Path(tmp))
                run_contract_tests(self, pathlib.Path(tmp))

    def test_every_contract_sample_declares_tests(self):
        for sample in discovery.discover(kind=discovery.CONTRACTS):
            with self.subTest(sample.name):
                self.assertTrue(
                    (sample.definitions / "Scenarios.ymal").is_file(),
                    f"run: python codegen/generate_contracts.py --init-tests --only {sample.name}",
                )

    def test_every_contract_sample_generates_solution_and_scenario_runners(self):
        for sample in discovery.discover(kind=discovery.CONTRACTS):
            with self.subTest(sample.name):
                files = contract_sample.files(sample)
                self.assertIn(f"csharp/{sample.name}.slnx", files)
                self.assertIn("tests/csharp/ScenarioTests.csproj", files)
                self.assertIn("tests/csharp/ScenarioTests.cs", files)
                self.assertIn("tests/java/ScenarioTests.java", files)

    def test_declared_tests_that_disagree_with_the_yaml_stop_generation(self):
        sample = discovery.locate("product-catalog")
        with tempfile.TemporaryDirectory() as tmp:
            definitions = pathlib.Path(tmp) / "definitions"
            shutil.copytree(sample.definitions, definitions)
            tests = definitions / "Scenarios.ymal"
            tests.write_text(
                tests.read_text(encoding="utf-8").replace("Product:", "Missing:", 1),
                encoding="utf-8",
            )
            with self.assertRaisesRegex(
                gen.GenerationError, "Scenarios.ymal does not match"
            ):
                gen.generate(
                    definitions,
                    sample.name,
                    sample.v1_model_paths,
                    sample.root_paths,
                    sample.targets,
                )

    def test_a_host_service_gets_a_handler_interface_in_both_languages(self):
        """Only the boundary is generated; a sample without services gets no handler."""
        files = contract_sample.files(discovery.locate("high-assurance-banking"))
        csharp = files["csharp/Services/ITransferFundsHandler.g.cs"].decode()
        java = files[
            "java/highassurancebanking/generated/services/TransferFundsHandler.java"
        ].decode()
        self.assertIn("Task<TransferFundsResult> HandleAsync", csharp)
        self.assertIn(
            "TransferFundsResult handle(String subject, String tenantId, TransferFundsRequest input)",
            java,
        )
        plain = contract_sample.files(discovery.locate("mapping-benchmark"))
        self.assertEqual([p for p in plain if "Handler" in p], [])

    def test_a_sample_is_generated_from_its_manifest(self):
        """roots bind a v1 root once; v1Models import models only: the two ways a manifest reaches the compiler."""
        supply, catalog = (
            discovery.locate("supply-chain"),
            discovery.locate("product-catalog"),
        )
        self.assertEqual([supply.definitions / "advanced.yaml"], supply.root_paths)
        self.assertEqual(
            [ROOT / "src/conformance/configuration/valid/customer-integration.yaml"],
            catalog.v1_model_paths,
        )
        for sample in (supply, catalog):
            generated = gen.generate(
                sample.definitions,
                sample.name,
                sample.v1_model_paths,
                sample.root_paths,
                sample.targets,
            )
            packaged = contract_sample.files(sample)

            # Packaging may add README, source definitions and workspace files.
            # Every compiler-generated artifact must nevertheless be preserved unchanged.
            self.assertTrue(set(generated).issubset(packaged))
            self.assertEqual(
                generated,
                {
                    path: content
                    for path, content in packaged.items()
                    if path in generated
                },
            )

    def test_a_root_bound_twice_is_bound_once(self):
        supply = discovery.locate("supply-chain")
        root = supply.definitions / "advanced.yaml"
        self.assertEqual(
            gen.generate(supply.definitions, "supply-chain", (), [root]),
            gen.generate(supply.definitions, "supply-chain", (), [root, root]),
        )


@unittest.skipUnless(shutil.which("node"), "node is not installed")
class AppGenerator(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.spec = pathlib.Path(self.tmp.name) / "spec"
        from_app_generator(self.spec)

    def tearDown(self):
        self.tmp.cleanup()

    def test_form_yaml_compiles_into_code(self):
        files = gen.generate(self.spec / "definitions", "Shop")
        for expected in (
            "csharp/Entities/Customer.g.cs",
            "java/shop/generated/entities/Order.java",
            "csharp/Evidence/ReviewCustomerRequest.g.cs",
            "platform/manifest.v1.json",
        ):
            self.assertIn(expected, files)
        compile_output(self, files, pathlib.Path(self.tmp.name) / "out")

    def test_scaffolder_takes_the_downloaded_zip(self):
        workspace = pathlib.Path(self.tmp.name) / "workspace"
        with contextlib.redirect_stdout(io.StringIO()):
            code = foundgine_init.main(
                ["--path", str(workspace), "--from", f"{self.spec}.zip", "--yes"]
            )
        self.assertEqual(code, 0)
        self.assertEqual(
            (workspace / "definitions/foundgine.root.yaml").read_bytes(),
            (self.spec / "definitions/foundgine.root.yaml").read_bytes(),
        )


class UnsafeSpec(unittest.TestCase):
    def test_paths_outside_the_workspace_are_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            archive = pathlib.Path(tmp) / "bad.zip"
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr("definitions/../../evil.yaml", "x: 1")
            with self.assertRaises(SystemExit):
                foundgine_init.read_spec(archive)


if __name__ == "__main__":
    unittest.main()
