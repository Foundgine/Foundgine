"""App generator -> YAML -> typed C#/Java. Compile and Node tests are skipped when the tool is not installed."""
import contextlib, io, json, pathlib, shutil, subprocess, sys, tempfile, unittest, zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "codegen"), str(ROOT / "tools")]
from foundgine_codegen import contracts_gen as gen  # noqa: E402
from foundgine_platform.contracts import SCHEMA_BY_KIND  # noqa: E402
import foundgine_init  # noqa: E402

SAMPLES = ROOT / "codegen" / "samples"
PROCUREMENT = ROOT / "codegen" / "apps" / "Procurement" / "definitions"
FORM = {"name": "Shop", "stack": "Both .NET and Java", "domain": "sales",
        "entities": "Customer: name, email (personal)\nOrder: total, placedOn:date, status",
        "relationships": "Customer has many Orders", "intents": "Review customer orders\nUpdate order status"}


def from_app_generator(folder: pathlib.Path) -> None:
    script = ("const fs=require('fs'),path=require('path');const s=require(process.argv[1]);"
              "const m=s.build(JSON.parse(process.argv[2]));const out=process.argv[3];"
              "for(const [p,t] of Object.entries(m.files)){const f=path.join(out,p);"
              "fs.mkdirSync(path.dirname(f),{recursive:true});fs.writeFileSync(f,t)}"
              "fs.writeFileSync(out+'.zip',s.zip(m.files));")
    subprocess.run(["node", "-e", script, str(ROOT / "docs-site" / "assets" / "spec-yaml.js"), json.dumps(FORM), str(folder)],
                   check=True)


def compile_output(test, files, folder: pathlib.Path) -> None:
    for relative, data in files.items():
        (folder / relative).parent.mkdir(parents=True, exist_ok=True)
        (folder / relative).write_bytes(data)
    if shutil.which("javac"):
        sources = [str(p) for p in (folder / "java").rglob("*.java")]
        result = subprocess.run(["javac", "-d", str(folder / "classes"), *sources], capture_output=True, text=True)
        test.assertEqual(result.returncode, 0, result.stderr[-3000:])
    if shutil.which("dotnet"):
        result = subprocess.run(["dotnet", "build", str(folder / "csharp" / "Generated.csproj"), "--nologo", "-v", "q"],
                                capture_output=True, text=True)
        test.assertEqual(result.returncode, 0, result.stdout[-3000:])


class Contracts(unittest.TestCase):
    def test_schema_mirror_is_current(self):
        self.assertEqual(gen.schema_drift(), [], "run: python codegen/generate_contracts.py")

    def test_every_schema_concept_and_kind_has_a_type(self):
        types = gen.Types()
        concepts = {p.name.split(".")[0] for p in gen.CODEGEN_SCHEMAS.rglob("*.schema.json")} - {"common"}
        self.assertEqual(set(types.roots), {gen.pascal(c) for c in concepts})
        self.assertEqual(set(SCHEMA_BY_KIND), set(types.roots) - gen.DERIVED)

    def test_checked_in_application_is_deterministic_and_compiles(self):
        files = gen.generate(PROCUREMENT, "Procurement")
        self.assertEqual(files, gen.generate(PROCUREMENT, "Procurement"))
        with tempfile.TemporaryDirectory() as tmp:
            compile_output(self, files, pathlib.Path(tmp))

    def test_platform_examples_generate_and_compile(self):
        examples = SAMPLES / "platform-examples"
        cases = [("product-catalog", (ROOT / "src/conformance/configuration/valid/customer-integration.yaml",), ()),
                 ("supply-chain", (), (SAMPLES / "supply-chain/definitions/supply-chain/advanced.yaml",))]
        for name, v1, v1_bind in cases:
            with self.subTest(name), tempfile.TemporaryDirectory() as tmp:
                compile_output(self, gen.generate(examples / name, name, v1, v1_bind), pathlib.Path(tmp))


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
        for expected in ("csharp/Entities/Customer.g.cs", "java/shop/generated/entities/Order.java",
                         "csharp/Evidence/ReviewCustomerRequest.g.cs", "platform/manifest.v1.json"):
            self.assertIn(expected, files)
        compile_output(self, files, pathlib.Path(self.tmp.name) / "out")

    def test_scaffolder_takes_the_downloaded_zip(self):
        workspace = pathlib.Path(self.tmp.name) / "workspace"
        with contextlib.redirect_stdout(io.StringIO()):
            code = foundgine_init.main(["--path", str(workspace), "--from", f"{self.spec}.zip", "--yes"])
        self.assertEqual(code, 0)
        self.assertEqual((workspace / "definitions/foundgine.root.yaml").read_bytes(),
                         (self.spec / "definitions/foundgine.root.yaml").read_bytes())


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
