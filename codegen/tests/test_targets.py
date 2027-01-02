"""`targets:` shapes: naming, navigations, owned values and rejection of typos."""

import pathlib, sys, unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "codegen"), str(ROOT / "src" / "platform" / "compiler")]
from foundgine_codegen import contracts_gen as gen  # noqa: E402

SHOP = ROOT / "codegen" / "input" / "shop-comparison" / "definitions"


class Targets(unittest.TestCase):
    def render(self, **target):
        base = {"id": "t", "namespace": "A.B", "exclude": {"OrderLine": ["order"]}}
        return gen.generate(SHOP, "shop-comparison", targets=[base | target])

    def test_suffix_rename_and_navigations(self):
        row = self.render(
            suffix="Row",
            references="required",
            rename={"OrderLine": {"Quantity": "Qty"}},
        )["targets/t/OrderLineRow.g.cs"].decode()
        self.assertIn("public int Qty { get; set; }", row)
        self.assertIn("public ProductRow Product { get; set; } = null!;", row)
        self.assertNotIn("Order { get;", row)

    def test_init_and_readonly_collections(self):
        order = self.render(accessors="init", collections="readonly")[
            "targets/t/Order.g.cs"
        ].decode()
        self.assertIn(
            "public IReadOnlyList<OrderLine> Lines { get; init; } = new List<OrderLine>();",
            order,
        )

    def test_record_style_types_defaults_and_members(self):
        out = self.render(
            style="record",
            accessors="init",
            types={"*": {"ProductId": "ProductKey"}, "Product": {"Id": "ProductKey"}},
            defaults={"OrderLine": {"Quantity": "1"}},
            members={"OrderLine": {"Note": "string?"}},
        )
        line = out["targets/t/OrderLine.g.cs"].decode()
        self.assertIn("public sealed record OrderLine(", line)
        self.assertIn("ProductKey ProductId", line)
        self.assertIn("int Quantity = 1", line)
        self.assertIn("public string? Note { get; init; }", line)
        self.assertIn("ProductKey Id", out["targets/t/Product.g.cs"].decode())

    def test_members_are_not_retyped_by_wildcard(self):
        line = self.render(
            types={"*": {"Note": "int"}}, members={"OrderLine": {"Note": "string?"}}
        )["targets/t/OrderLine.g.cs"].decode()
        self.assertIn("public string? Note { get; set; }", line)

    def test_models_can_be_loaded_from_the_canonical_advanced_root(self):
        supply = ROOT / "codegen" / "input" / "supply-chain" / "definitions"
        base = {
            "id": "t",
            "namespace": "A.B",
            "models": ["Company"],
            "exclude": {"Company": ["businessUnits"]},
        }
        wide = base | {
            "from": "advanced.yaml",
        }
        narrow = gen.generate(
            supply, "supply-chain", (), [supply / "advanced.yaml"], [base]
        )["targets/t/Company.g.cs"].decode()
        full = gen.generate(
            supply, "supply-chain", (), [supply / "advanced.yaml"], [wide]
        )["targets/t/Company.g.cs"].decode()
        self.assertIn("string Name", narrow)
        self.assertIn("string Name", full)
        with self.assertRaises(gen.GenerationError):
            gen.generate(
                supply,
                "supply-chain",
                (),
                [supply / "advanced.yaml"],
                [wide | {"from": "missing.yaml"}],
            )

    def test_java_records_are_generated_from_the_same_target_models(self):
        supply = ROOT / "codegen" / "input" / "supply-chain" / "definitions"
        import yaml

        manifest = yaml.safe_load((supply.parent / "codegen.yaml").read_text())
        target = next(t for t in manifest["targets"] if t["id"] == "domain-yaml")
        generated = gen.generate(
            supply, "supply-chain", (), [supply / "advanced.yaml"], [target]
        )
        java = generated[
            "java/com/foundgine/samples/supplychain/advanced/yaml/domain/DomainModels.java"
        ].decode()
        self.assertIn("public record Company(", java)
        self.assertIn("public record Product(", java)
        self.assertIn("BigDecimal unitPrice", java)
        self.assertIn("Generated from the shared Supply Chain YAML contract", java)

    def test_mistakes_are_rejected(self):
        for bad in (
            {"colour": "red"},
            {"models": ["Nope"]},
            {"models": ["Order"]},
            {"accessors": "get"},
            {"rename": {"Order": {"Totl": "T"}}},
            {"namespace": ""},
            {"style": "struct"},
            {"types": {"Nope": {"X": "int"}}},
            {"defaults": {"Order": {"Nope": "1"}}},
        ):
            with self.subTest(bad=bad), self.assertRaises(gen.GenerationError):
                self.render(**bad)


if __name__ == "__main__":
    unittest.main()
