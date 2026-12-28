"""Every builder template, downloaded from the real page, is a valid codegen/input sample that generates."""

import json, pathlib, shutil, subprocess, sys, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "codegen"), str(ROOT / "src" / "platform" / "compiler")]
from foundgine_codegen import contract_sample, discovery  # noqa: E402

HAS_JSDOM = (
    bool(shutil.which("node"))
    and subprocess.run(
        ["node", "-e", "require('jsdom')"], capture_output=True
    ).returncode
    == 0
)


@unittest.skipUnless(HAS_JSDOM, "node with jsdom is not installed")
class WebsiteRepoZip(unittest.TestCase):
    def test_every_template_generates(self):
        with tempfile.TemporaryDirectory() as tmp:
            run = subprocess.run(
                ["node", str(ROOT / "codegen" / "tests" / "website_repo_zip.js"), tmp],
                capture_output=True,
                text=True,
            )
            self.assertEqual(run.returncode, 0, run.stderr)
            names = json.loads(run.stdout)
            self.assertTrue(names)
            apps = sorted(pathlib.Path(tmp).glob("*/codegen/input/*"))
            self.assertEqual(len(apps), len(names))
            for app in apps:
                with self.subTest(app=app.name):
                    files = contract_sample.files(discovery.read(app))
                    self.assertIn("csharp/Contracts.g.cs", files)
                    self.assertTrue(
                        any(p.startswith("csharp/Entities/") for p in files)
                    )


if __name__ == "__main__":
    unittest.main()
