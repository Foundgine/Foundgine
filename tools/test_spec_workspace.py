"""The app generator page builds a whole workspace in the browser (docs-site/assets/spec-workspace.js). It must give exactly the
files that `foundgine init --from <the YAML> --generate` writes, so the same form can be used either way. Needs node, pyyaml."""

import contextlib, io, json, pathlib, shutil, subprocess, sys, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))
import foundgine_init  # noqa: E402

ASSETS = ROOT / "docs-site" / "assets"
BASE = {
    "name": "Shop",
    "stack": ".NET 10",
    "domain": "sales",
    "entities": "Customer (aka client): name*, email (personal), nickname?\nOrder: total, placedOn:date, status",
    "relationships": "Customer has many Orders",
    "intents": "Review customer orders\nUpdate order status",
}
FORMS = {
    "plain": {},
    "interfaces": {
        "api_rest": "on",
        "api_graphql": "on",
        "workflow_temporal": "on",
        "provider_redis": "on",
        "ext_keycloak": "on",
    },
    "everything": {
        "useRoles": "on",
        "roles": "Sales manager: read Customer, Order; update Order\nAdmin: all",
        "tenancy": "on",
        "requireClaims": "on",
        "composition": "on",
        "crud": "on",
        "idType": "uuid",
        "api_mcp": "on",
        "provider_kafka": "on",
        "provider_pgvector": "on",
    },
    "java": {"stack": "Java 27", "api_rest": "on"},
    "both": {"stack": "Both .NET and Java", "provider_elasticsearch": "on"},
    "three-entities": {
        "name": "Supply Chain ERP",
        "entities": "Supplier: name*\nPart: sku*, price:decimal\nOrder: placedOn:date\nLine: quantity:int32",
        "relationships": "Supplier has many Parts\nOrder has many Lines\nPart has many Lines",
        "intents": "Search suppliers",
    },
}
SCRIPT = (
    "const fs=require('fs'),path=require('path');const y=require(process.argv[1]),w=require(process.argv[2]);"
    "const m=y.build(JSON.parse(process.argv[3]));const out=process.argv[4];"
    "const put=(root,files)=>{for(const [p,t] of Object.entries(files)){const f=path.join(root,p);fs.mkdirSync(path.dirname(f),{recursive:true});fs.writeFileSync(f,t)}};"
    "put(out+'/yaml',m.files);const ws=w.build(m);put(out+'/site',ws.files);"
    "fs.writeFileSync(out+'/site.zip',y.zip(Object.fromEntries(Object.entries(ws.files).map(([p,t])=>[ws.app+'/'+p,t]))));"
    "console.log(JSON.stringify({notes:ws.notes}));"
)


def tree(folder):
    return {
        f.relative_to(folder).as_posix(): f.read_bytes()
        for f in sorted(folder.rglob("*"))
        if f.is_file()
    }


@unittest.skipUnless(shutil.which("node"), "node is not installed")
class SpecWorkspace(unittest.TestCase):
    def test_embedded_templates_are_current(self):
        done = subprocess.run(
            [
                sys.executable,
                str(ROOT / "tools" / "build-spec-templates.py"),
                "--check",
            ],
            capture_output=True,
            text=True,
        )
        self.assertEqual(done.returncode, 0, done.stderr)

    def test_site_workspace_equals_init_and_generate(self):
        for label, extra in FORMS.items():
            with self.subTest(label), tempfile.TemporaryDirectory() as tmp:
                tmp = pathlib.Path(tmp)
                done = subprocess.run(
                    [
                        "node",
                        "-e",
                        SCRIPT,
                        str(ASSETS / "spec-yaml.js"),
                        str(ASSETS / "spec-workspace.js"),
                        json.dumps(BASE | extra),
                        str(tmp),
                    ],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(done.returncode, 0, done.stderr)
                reference = tmp / "reference"
                with contextlib.redirect_stdout(io.StringIO()):
                    code = foundgine_init.main(
                        [
                            "--path",
                            str(reference),
                            "--from",
                            str(tmp / "yaml"),
                            "--yes",
                            "--generate",
                        ]
                    )
                self.assertEqual(code, 0)
                site, expected = tree(tmp / "site"), tree(reference)
                self.assertEqual(sorted(site), sorted(expected))
                for path in expected:
                    self.assertEqual(site[path], expected[path], f"{path} differs")
                if "java" in (BASE | extra)["stack"].lower():
                    self.assertTrue(
                        json.loads(done.stdout)["notes"],
                        "java choice should be reported",
                    )
                else:
                    self.assertEqual(json.loads(done.stdout)["notes"], [])

    def test_features_survive_and_defaults_stay_without_them(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            for label in ("plain", "interfaces"):
                folder = tmp / label
                subprocess.run(
                    [
                        "node",
                        "-e",
                        SCRIPT,
                        str(ASSETS / "spec-yaml.js"),
                        str(ASSETS / "spec-workspace.js"),
                        json.dumps(BASE | FORMS[label]),
                        str(folder),
                    ],
                    check=True,
                    capture_output=True,
                )
            self.assertIn(
                "redis: true", (tmp / "interfaces/site/foundgine.yaml").read_text()
            )
            self.assertNotIn(
                "keycloak: false", (tmp / "interfaces/site/foundgine.yaml").read_text()
            )
            self.assertIn(
                "api: [rest, graphql, mcp]",
                (tmp / "plain/site/foundgine.yaml").read_text(),
            )


if __name__ == "__main__":
    unittest.main()
