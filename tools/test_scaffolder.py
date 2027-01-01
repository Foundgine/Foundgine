import contextlib, io, json, pathlib, sys, tempfile, unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import foundgine_generate as gen, foundgine_init as init


def run(mod, *args):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        try:
            code = mod.main(list(args))
        except SystemExit as e:
            code = e.code if isinstance(e.code, int) else 2
            out.write(str(e.code))
    return code, out.getvalue()


class Scaffolder(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name) / "shop"

    def tearDown(self):
        self.tmp.cleanup()

    def make(self, lang="csharp"):
        self.assertEqual(
            run(init, "--path", str(self.root), "--lang", lang, "--yes")[0], 0
        )

    def files(self):
        return sorted(
            str(p.relative_to(self.root)).replace("\\", "/")
            for p in self.root.rglob("*")
            if p.is_file()
        )

    def test_features_from_the_form_are_carried_and_identity_stays_the_tools(self):
        import yaml

        spec = pathlib.Path(self.tmp.name) / "spec"
        (spec / "definitions").mkdir(parents=True)
        self.make("csharp")
        (spec / "definitions" / "foundgine.root.yaml").write_bytes(
            (self.root / "definitions/foundgine.root.yaml").read_bytes()
        )
        (spec / "foundgine.yaml").write_text(
            'workspace:\n  name: Other\n  namespace: Other\n  foundgineVersion: "9"\nlanguages:\n- java\nfeatures:\n  api:\n  - "rest"\n  providers:\n    redis: true\n'
        )
        target = pathlib.Path(self.tmp.name) / "carried"
        self.assertEqual(
            run(
                init,
                "--path",
                str(target),
                "--lang",
                "csharp",
                "--name",
                "Shop",
                "--from",
                str(spec),
                "--yes",
            )[0],
            0,
        )
        settings = yaml.safe_load((target / "foundgine.yaml").read_text())
        self.assertEqual(
            settings["features"], {"api": ["rest"], "providers": {"redis": True}}
        )
        self.assertEqual(
            (
                settings["workspace"]["name"],
                settings["workspace"]["foundgineVersion"],
                settings["languages"],
            ),
            ("Shop", "3.5.1", ["csharp"]),
        )

    def test_no_features_in_the_spec_keeps_the_template_defaults(self):
        spec = pathlib.Path(self.tmp.name) / "spec"
        (spec / "definitions").mkdir(parents=True)
        self.make("csharp")
        (spec / "definitions" / "foundgine.root.yaml").write_bytes(
            (self.root / "definitions/foundgine.root.yaml").read_bytes()
        )
        (spec / "foundgine.yaml").write_text("languages:\n- csharp\n")
        target = pathlib.Path(self.tmp.name) / "kept"
        run(
            init,
            "--path",
            str(target),
            "--lang",
            "csharp",
            "--name",
            "Shop",
            "--from",
            str(spec),
            "--yes",
        )
        self.assertEqual(
            (target / "foundgine.yaml").read_bytes(),
            (self.root / "foundgine.yaml").read_bytes(),
        )

    def test_option2_reads_language_from_foundgine_yaml(self):
        self.make("csharp")
        code, out = run(gen, "--path", str(self.root), "--yes")
        self.assertEqual(code, 0, out)
        self.assertTrue((self.root / "dotnet/Shop.slnx").is_file())
        self.assertFalse((self.root / "java").exists())

    def test_java_only_creates_no_dotnet_folder(self):
        self.make("java")
        code, out = run(gen, "--path", str(self.root), "--yes")
        self.assertEqual(code, 0)
        self.assertIn("not implemented yet", out)
        self.assertFalse((self.root / "dotnet").exists())

    def test_second_run_changes_nothing(self):
        self.make()
        run(gen, "--path", str(self.root), "--yes")
        before = {f: (self.root / f).read_bytes() for f in self.files()}
        code, out = run(gen, "--path", str(self.root), "--yes")
        self.assertEqual(code, 0)
        self.assertIn("0 created, 0 updated", out)
        self.assertEqual(
            before, {f: (self.root / f).read_bytes() for f in self.files()}
        )

    def test_edited_generated_file_is_reported_and_kept_until_force(self):
        self.make()
        run(gen, "--path", str(self.root), "--yes")
        f = self.root / "dotnet/src/Shop.Api/Generated/ShopEndpoints.cs"
        f.write_text("// mine\n")
        code, out = run(gen, "--path", str(self.root), "--yes")
        self.assertEqual(code, 1)
        self.assertIn("EDITED", out)
        self.assertEqual(f.read_text(), "// mine\n")
        code, out = run(gen, "--path", str(self.root), "--yes", "--force")
        self.assertEqual(code, 0)
        self.assertNotEqual(f.read_text(), "// mine\n")

    def test_user_files_are_never_overwritten_but_are_recreated_if_deleted(self):
        self.make()
        run(gen, "--path", str(self.root), "--yes")
        prog = self.root / "dotnet/src/Shop.Api/Program.cs"
        prog.write_text("// my program\n")
        run(gen, "--path", str(self.root), "--yes", "--force")
        self.assertEqual(prog.read_text(), "// my program\n")
        prog.unlink()
        run(gen, "--path", str(self.root), "--yes")
        self.assertIn("AddFoundgine", prog.read_text())

    def test_yaml_change_updates_generated_tests_only(self):
        self.make()
        run(gen, "--path", str(self.root), "--yes")
        root_yaml = self.root / "definitions/foundgine.root.yaml"
        (self.root / "definitions/domains/shop/models/product.yaml").write_text(
            "models:\n- name: Product\n  version: v1\n  properties:\n  - {name: Id, type: int32, classification: identifier}\n  semantic: {relationships: []}\n"
        )
        root_yaml.write_text(
            root_yaml.read_text().replace(
                "include:\n", "include:\n- domains/shop/models/product.yaml\n"
            )
        )
        code, out = run(gen, "--path", str(self.root), "--yes")
        self.assertEqual(code, 0)
        self.assertIn("1 updated", out)
        self.assertIn(
            "Equal(3, contract.SemanticModel.Entities.Count)",
            (
                self.root
                / "dotnet/tests/Shop.Tests/Generated/GeneratedContractTests.cs"
            ).read_text(),
        )

    def test_lock_records_only_generated_files(self):
        self.make()
        run(gen, "--path", str(self.root), "--yes")
        lock = json.loads((self.root / "foundgine.lock").read_text())["files"]
        self.assertTrue(lock and all("/Generated/" in k for k in lock))

    def test_dry_run_writes_nothing(self):
        self.make()
        code, out = run(gen, "--path", str(self.root), "--yes", "--dry-run")
        self.assertEqual(code, 0)
        self.assertIn("create", out)
        self.assertFalse((self.root / "dotnet").exists())

    def test_no_unresolved_tokens_and_expected_counts(self):
        self.make()
        run(gen, "--path", str(self.root), "--yes")
        for f in self.files():
            if f.startswith("dotnet/"):
                self.assertNotIn("{{", (self.root / f).read_text(), f)
        t = (
            self.root / "dotnet/tests/Shop.Tests/Generated/GeneratedContractTests.cs"
        ).read_text()
        self.assertIn("Equal(2, contract.SemanticModel.Entities.Count)", t)
        self.assertIn("Equal(2, contract.Integration.DatabaseSources.Count)", t)

    def test_init_can_chain_into_generate(self):
        code, out = run(
            init, "--path", str(self.root), "--lang", "csharp", "--yes", "--generate"
        )
        self.assertEqual(code, 0, out)
        self.assertTrue((self.root / "dotnet/Shop.slnx").is_file())

    def test_missing_workspace_is_an_error(self):
        code, out = run(gen, "--path", str(self.root), "--yes")
        self.assertNotEqual(code, 0)
        self.assertIn("run option 1", out)


if __name__ == "__main__":
    unittest.main()
