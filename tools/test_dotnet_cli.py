"""Parity of the .NET tool with the Python reference. FOUNDGINE_CLI is the command to test, e.g. "foundgine"
or "dotnet path/to/Foundgine.Cli.dll"; the tests are skipped without it."""

import os, pathlib, shlex, subprocess, sys, tempfile, unittest, zipfile

TOOLS = pathlib.Path(__file__).resolve().parent
CLI = shlex.split(os.environ.get("FOUNDGINE_CLI", ""))
PY = {
    "init": [sys.executable, str(TOOLS / "foundgine_init.py")],
    "generate": [sys.executable, str(TOOLS / "foundgine_generate.py")],
}


def tree(root):
    return {
        p.relative_to(root).as_posix(): p.read_bytes()
        for p in root.rglob("*")
        if p.is_file()
    }


@unittest.skipUnless(CLI, "set FOUNDGINE_CLI to test the .NET tool")
class Parity(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        base = pathlib.Path(self.tmp.name)
        self.py, self.net = base / "py" / "shop", base / "net" / "shop"

    def tearDown(self):
        self.tmp.cleanup()

    def both(self, command, *args, expect=0):
        outputs = []
        for cmd, root in ((PY[command], self.py), (CLI + [command], self.net)):
            r = subprocess.run(
                cmd + ["--path", str(root), "--yes", *args],
                capture_output=True,
                text=True,
                stdin=subprocess.DEVNULL,
            )
            self.assertEqual(r.returncode, expect, r.stdout + r.stderr)
            outputs.append(r.stdout + r.stderr)
        self.assertEqual(tree(self.py), tree(self.net))
        return outputs[1]

    def test_init_and_generate_are_byte_identical_for_every_language(self):
        for lang in ("csharp", "java", "both"):
            with self.subTest(lang):
                self.tearDown()
                self.setUp()
                self.both("init", "--lang", lang)
                self.both("generate")

    def test_second_run_edit_and_force(self):
        self.both("init", "--lang", "csharp")
        self.both("generate")
        self.assertIn("0 created, 0 updated", self.both("generate"))
        for root in (self.py, self.net):
            (root / "dotnet/src/Shop.Api/Generated/ShopEndpoints.cs").write_text(
                "// mine\n"
            )
        self.assertIn("EDITED", self.both("generate", expect=1))
        self.both("generate", "--force")

    def test_dry_run_and_init_chaining(self):
        self.both("init", "--lang", "csharp", "--dry-run")
        self.assertFalse(self.net.exists())
        self.both("init", "--lang", "csharp", "--generate")

    def test_from_zip(self):
        self.both("init", "--lang", "csharp")
        spec = pathlib.Path(self.tmp.name) / "spec.zip"
        with zipfile.ZipFile(spec, "w") as z:
            for rel, data in tree(self.net).items():
                z.writestr(rel, data)
        for root in (self.py, self.net):
            root.rename(root.with_name("old"))
        self.both("init", "--from", str(spec))

    def test_features_in_the_spec_are_carried_identically(self):
        self.both("init", "--lang", "csharp")
        spec = pathlib.Path(self.tmp.name) / "spec.zip"
        settings = (
            'workspace:\n  name: Shop\n  namespace: Shop\n  foundgineVersion: "3.5.0"\nlanguages:\n- csharp\n'
            'features:\n  api:\n  - "rest"\n  workflow: "temporal"\n  providers:\n    redis: true\n'
        )
        with zipfile.ZipFile(spec, "w") as z:
            z.writestr("foundgine.yaml", settings)
            z.writestr(
                "definitions/foundgine.root.yaml",
                (self.net / "definitions/foundgine.root.yaml").read_bytes(),
            )
        for root in (self.py, self.net):
            root.rename(root.with_name("old"))
        self.both("init", "--from", str(spec))
        self.assertIn('workflow: "temporal"', (self.net / "foundgine.yaml").read_text())

    def test_unsafe_zip_and_non_empty_folder_are_refused(self):
        spec = pathlib.Path(self.tmp.name) / "bad.zip"
        with zipfile.ZipFile(spec, "w") as z:
            z.writestr("definitions/../../evil.yaml", "a: 1")
        r = subprocess.run(
            CLI
            + [
                "init",
                "--path",
                str(self.net),
                "--lang",
                "csharp",
                "--yes",
                "--from",
                str(spec),
            ],
            capture_output=True,
            text=True,
        )
        self.assertEqual(r.returncode, 2)
        self.assertIn("unsafe path", r.stderr)
        self.assertFalse(self.net.exists())
        self.net.mkdir(parents=True)
        (self.net / "x").write_text("x")
        r = subprocess.run(
            CLI + ["init", "--path", str(self.net), "--lang", "csharp", "--yes"],
            capture_output=True,
            text=True,
        )
        self.assertEqual(r.returncode, 2)
        self.assertIn("not empty", r.stderr)


if __name__ == "__main__":
    unittest.main()
