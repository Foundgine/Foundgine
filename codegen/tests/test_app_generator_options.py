"""App generator form: simple by default, hard concepts only when the form asks for them.

Every combination is checked three ways: the v1 schema (tools/check_workspace_yaml.py), the platform compiler and the
typed code generator. Needs node, pyyaml and jsonschema; skipped without node."""

import contextlib, io, json, os, pathlib, shutil, subprocess, sys, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path[:0] = [
    str(ROOT / "codegen"),
    str(ROOT / "tools"),
    str(ROOT / "src" / "platform" / "compiler"),
]
from foundgine_codegen import contracts_gen as gen  # noqa: E402
import foundgine_init  # noqa: E402

BASE = {
    "name": "Shop",
    "stack": ".NET 10",
    "domain": "sales",
    "entities": "Customer (aka client): name*, email (personal), nickname?\nOrder: total, placedOn:date, status",
    "relationships": "Customer has many Orders",
    "intents": "Review customer orders\nUpdate order status",
}
HARD = (
    "tenant",
    "authorization",
    "requiredClaims",
    "security",
    "composition",
    "dimensions",
    "policyRef",
)
# One switch at a time. Each is the whole of what that choice may add.
SWITCHES = {
    "tenancy": {"tenancy": "on"},
    "claims": {"requireClaims": "on"},
    "roles": {
        "useRoles": "on",
        "roles": "Sales manager: read Customer, Order; update Order\nAdmin: all",
    },
    "composition": {"composition": "on"},
    "crud": {"crud": "on"},
    "uuid": {"idType": "uuid"},
    "int64": {"idType": "int64"},
    "declared-names": {"naming": "declared", "schema": "shop"},
    "interfaces": {
        "api_rest": "on",
        "api_graphql": "on",
        "workflow_temporal": "on",
        "provider_redis": "on",
        "ext_keycloak": "on",
    },
}
EVERYTHING = {
    k: v for s in SWITCHES.values() for k, v in s.items() if k not in ("idType",)
} | {"idType": "uuid"}

SCRIPT = (
    "const fs=require('fs'),path=require('path');const s=require(process.argv[1]);"
    "const m=s.build(JSON.parse(process.argv[2]));const out=process.argv[3];"
    "for(const [p,t] of Object.entries(m.files)){const f=path.join(out,p);fs.mkdirSync(path.dirname(f),{recursive:true});fs.writeFileSync(f,t)}"
    "fs.writeFileSync(out+'.zip',s.zip(m.files));console.log(JSON.stringify({warnings:m.warnings,options:m.options}));"
)


@unittest.skipUnless(shutil.which("node"), "node is not installed")
class FormOptions(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.cache = {}

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def build(self, name, extra=None):
        if name not in self.cache:
            folder = pathlib.Path(self.tmp.name) / name
            out = subprocess.run(
                [
                    "node",
                    "-e",
                    SCRIPT,
                    str(ROOT / "docs-site/assets/spec-yaml.js"),
                    json.dumps(BASE | (extra or {})),
                    str(folder),
                ],
                check=True,
                capture_output=True,
                text=True,
            ).stdout
            self.cache[name] = (folder, json.loads(out))
        return self.cache[name]

    @staticmethod
    def text(folder):
        return "\n".join(
            p.read_text()
            for p in sorted(folder.rglob("*.yaml"))
            if p.name != "foundgine.yaml"
        )

    def files(self, folder):
        return {
            p.relative_to(folder).as_posix() for p in folder.rglob("*") if p.is_file()
        }

    def test_default_form_contains_no_hard_concept(self):
        folder, meta = self.build("simple")
        text = self.text(folder)
        for word in HARD:
            self.assertNotIn(word.lower(), text.lower(), word)
        self.assertNotIn("features", (folder / "foundgine.yaml").read_text())
        self.assertEqual(meta["warnings"], [])
        self.assertNotIn("definitions/authorization.yaml", self.files(folder))
        self.assertNotIn(
            "definitions/platform/semantic/composition.yaml", self.files(folder)
        )

    def test_a_switch_off_stays_off(self):
        folder, _ = self.build(
            "off",
            {
                "tenancy": "off",
                "composition": "",
                "useRoles": "false",
                "crud": "no",
                "requireClaims": "0",
            },
        )
        self.assertEqual(self.files(folder), self.files(self.build("simple")[0]))

    def test_each_switch_adds_only_its_own_concept(self):
        simple = self.text(self.build("simple")[0])
        expects = {
            "tenancy": ("tenantid", "same-tenant"),
            "claims": ("sales.read",),
            "roles": ("salesmanager", 'default: "deny"'),
            "composition": ("composition",),
            "crud": ("order.delete",),
            "uuid": ("uuid",),
            "int64": ("int64",),
        }
        for name, extra in SWITCHES.items():
            with self.subTest(name):
                folder, meta = self.build(name, extra)
                text = self.text(folder).lower()
                for token in expects.get(name, ()):
                    self.assertIn(token.lower(), text)
                for other, words in {
                    "tenancy": ("tenantid",),
                    "roles": ("authorization",),
                    "composition": ("composition",),
                    "claims": ("requiredclaims",),
                }.items():
                    if other != name and not (name == "interfaces"):
                        if other == "claims" and name == "tenancy":
                            continue  # tenancy's own policy uses claims
                        for w in words:
                            self.assertNotIn(
                                w, text, f"{w} leaked into the '{name}' switch"
                            )
                self.assertEqual(meta["warnings"], [])

    def test_interface_choices_are_recorded_only_when_ticked(self):
        folder, _ = self.build("interfaces", SWITCHES["interfaces"])
        import yaml

        features = yaml.safe_load((folder / "foundgine.yaml").read_text())["features"]
        self.assertEqual(
            features,
            {
                "api": ["rest", "graphql"],
                "workflow": "temporal",
                "providers": {"redis": True},
                "extensions": {"keycloak": True},
            },
        )

    def test_key_type_reaches_foreign_keys_and_bindings(self):
        folder, _ = self.build("uuid", SWITCHES["uuid"])
        order = (folder / "definitions/domains/sales/models/order.yaml").read_text()
        self.assertIn('name: "CustomerId"\n    type: "uuid"', order)
        self.assertIn(
            'valueGeneration: "none"',
            (folder / "definitions/domains/sales/integrations/order.yaml").read_text(),
        )

    def test_declared_names_keep_pascal_case_columns(self):
        folder, _ = self.build("declared-names", SWITCHES["declared-names"])
        binding = (
            folder / "definitions/domains/sales/integrations/customer.yaml"
        ).read_text()
        self.assertIn('table: "Customers"', binding)
        self.assertIn('schema: "shop"', binding)
        self.assertIn('key:\n    - "Id"', binding)

    def test_required_optional_and_alias_syntax(self):
        folder, _ = self.build("simple")
        customer = (
            folder / "definitions/domains/sales/models/customer.yaml"
        ).read_text()
        self.assertIn('name: "Name"\n    type: "string"\n    required: true', customer)
        self.assertIn(
            'name: "Nickname"\n    type: "string"\n    nullable: true', customer
        )
        self.assertIn('aliases:\n    - "Client"', customer)

    def test_role_grants_create_the_operations_they_need(self):
        folder, _ = self.build("roles", SWITCHES["roles"])
        self.assertIn(
            "order.update",
            (folder / "definitions/domains/sales/models/order.yaml").read_text(),
        )
        import yaml

        roles = yaml.safe_load((folder / "definitions/authorization.yaml").read_text())[
            "authorization"
        ]["roles"]
        self.assertEqual(
            roles["SalesManager"],
            {"read": {"Customer": {}, "Order": {}}, "update": ["Order"]},
        )
        self.assertEqual(sorted(roles["Admin"]), ["create", "delete", "read", "update"])

    def test_tenant_roles_get_a_row_filter(self):
        folder, _ = self.build("tenant-roles", {"tenancy": "on", **SWITCHES["roles"]})
        self.assertIn(
            "actor.TenantId == row.TenantId",
            (folder / "definitions/authorization.yaml").read_text(),
        )

    def test_unsupported_database_is_bound_as_postgres_with_a_warning(self):
        folder, meta = self.build("oracle", {"database": "SQL Server"})
        self.assertEqual(meta["options"]["engine"], "postgres")
        self.assertTrue(any("SQL Server" in w for w in meta["warnings"]))
        self.assertIn(
            "assets/postgres.yaml",
            (folder / "definitions/foundgine.root.yaml").read_text(),
        )

    def test_bad_roles_and_composition_without_a_has_many_warn(self):
        _, meta = self.build(
            "bad",
            {
                "useRoles": "on",
                "roles": "Clerk: read Invoices\nNoGrants",
                "composition": "on",
                "relationships": "",
            },
        )
        text = " ".join(meta["warnings"])
        for expected in (
            "'Invoices' is not a listed entity",
            "none could be read",
            "has many",
        ):
            self.assertIn(expected, text)

    def test_roles_listed_without_the_switch_are_not_enforced(self):
        folder, meta = self.build("roles-text", {"roles": "Admin: all"})
        self.assertNotIn("definitions/authorization.yaml", self.files(folder))
        self.assertTrue(any("Different roles" in w for w in meta["warnings"]))

    def test_every_combination_passes_schema_platform_compiler_and_code_generator(self):
        cases = {
            **{k: v for k, v in SWITCHES.items()},
            "simple": {},
            "everything": EVERYTHING,
        }
        for name, extra in cases.items():
            with self.subTest(name):
                folder, _ = self.build(name, extra)
                checked = subprocess.run(
                    [
                        sys.executable,
                        str(ROOT / "tools/check_workspace_yaml.py"),
                        str(ROOT),
                        str(folder),
                    ],
                    capture_output=True,
                    text=True,
                )
                self.assertEqual(checked.returncode, 0, checked.stdout + checked.stderr)
                compiled = subprocess.run(
                    [
                        sys.executable,
                        "-m",
                        "foundgine_platform",
                        "compile",
                        str(folder / "definitions/platform"),
                        "--v1-bind",
                        str(folder / "definitions/foundgine.root.yaml"),
                        "--out",
                        str(folder / "platform-out"),
                    ],
                    capture_output=True,
                    text=True,
                    cwd=ROOT / "src/platform/compiler",
                    env={"PYTHONPATH": ".", "PATH": "/usr/bin:/bin"},
                )
                self.assertEqual(
                    compiled.returncode, 0, compiled.stdout + compiled.stderr
                )
                first = gen.generate(folder / "definitions", "Shop")
                self.assertEqual(first, gen.generate(folder / "definitions", "Shop"))

    def test_scaffolder_takes_the_everything_zip(self):
        folder, _ = self.build("everything", EVERYTHING)
        workspace = pathlib.Path(self.tmp.name) / "workspace"
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(
                foundgine_init.main(
                    ["--path", str(workspace), "--from", f"{folder}.zip", "--yes"]
                ),
                0,
            )
        checked = subprocess.run(
            [
                sys.executable,
                str(ROOT / "tools/check_workspace_yaml.py"),
                str(ROOT),
                str(workspace),
            ],
            capture_output=True,
            text=True,
        )
        self.assertEqual(checked.returncode, 0, checked.stdout + checked.stderr)
        self.assertTrue((workspace / "definitions/authorization.yaml").is_file())

    def test_scaffolder_keeps_the_interfaces_the_form_recorded(self):
        import yaml

        folder, _ = self.build("interfaces", SWITCHES["interfaces"])
        workspace = pathlib.Path(self.tmp.name) / "workspace-features"
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(
                foundgine_init.main(
                    ["--path", str(workspace), "--from", f"{folder}.zip", "--yes"]
                ),
                0,
            )
        settings = yaml.safe_load((workspace / "foundgine.yaml").read_text())
        self.assertEqual(
            settings["features"],
            {
                "api": ["rest", "graphql"],
                "workflow": "temporal",
                "providers": {"redis": True},
                "extensions": {"keycloak": True},
            },
        )
        self.assertEqual(settings["workspace"]["name"], "Shop")


def _has_jsdom():
    if not shutil.which("node"):
        return False
    return (
        subprocess.run(
            ["node", "-e", "require('jsdom')"], capture_output=True
        ).returncode
        == 0
    )


@unittest.skipUnless(
    _has_jsdom(), "jsdom is not installed (npm install --no-save jsdom)"
)
class FormScreen(unittest.TestCase):
    def test_panels_open_only_when_ticked_and_nothing_leaks_when_closed(self):
        done = subprocess.run(
            ["node", str(ROOT / "codegen/tests/spec_form_ui.js")],
            capture_output=True,
            text=True,
            env={**os.environ, "PYTHON": sys.executable},
        )
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)


if __name__ == "__main__":
    unittest.main()
