"""Shop runtime adapters must be deterministic projections of the YAML contract."""

from pathlib import Path
import importlib.util
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = (
    ROOT / "codegen" / "input" / "shop-comparison" / "generator" / "generate_runtime.py"
)
spec = importlib.util.spec_from_file_location("shop_runtime_codegen", SCRIPT)
gen = importlib.util.module_from_spec(spec)
assert spec and spec.loader
spec.loader.exec_module(gen)


class ShopRuntimeGeneration(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.models, cls.integrations, cls.auth, cls.renames, cls.excludes = gen.load()

    def test_csharp_model_uses_yaml_relationships_and_storage_mappings(self):
        source = gen.generate_cs_model(
            self.models, self.integrations, self.renames, self.excludes
        )
        self.assertIn(
            "HasRelationship(x => x.Customer).To<Customer>().WithMany(x => x.Orders)",
            source,
        )
        self.assertIn('model.ToTable("tbl_order_line")', source)
        self.assertIn('model.Property(x => x.Name).HasColumnName("prod_title")', source)
        self.assertNotIn(
            "HasRelationship(x => x.Order)", source
        )  # target excludes OrderLine.order

    def test_java_model_and_jpa_entities_are_yaml_generated(self):
        model = gen.generate_java_model(
            self.models, self.integrations, self.renames, self.excludes
        )
        entity = gen.generate_java_entity(
            "Product",
            self.models["Product"],
            self.integrations["Product"],
            self.renames,
        )
        self.assertIn('m.hasMany("lines", OrderLine.class)', model)
        self.assertIn("hasForeignKeyOnSource(OrderLine::productId)", model)
        self.assertIn('@Table(name = "tbl_product")', entity)
        self.assertIn('@Column(name = "prod_title") private String name;', entity)

    def test_authorization_is_generated_for_both_languages(self):
        csharp = gen.generate_cs_auth(self.auth)
        java = gen.generate_java_auth(self.auth, self.models)
        for source in (csharp, java):
            self.assertIn("customer_id", source)
            self.assertIn("customer", source)
            self.assertIn("manager", source)
        self.assertIn("CustomerId", csharp)
        self.assertIn("customerId", java)
        self.assertIn("ReadNested<OrderLine>()", csharp)
        self.assertIn("readNested(OrderLine.class)", java)
        self.assertIn("actor.CustomerId == row.CustomerId", csharp)
        self.assertIn("ShopActor::customerId, Order::customerId", java)

    def test_generated_files_are_current(self):
        expected = {
            gen.CS_SAMPLE / "ShopModel.cs": gen.generate_cs_model(
                self.models, self.integrations, self.renames, self.excludes
            ),
            gen.CS_BENCH / "ShopModel.cs": gen.generate_cs_model(
                self.models, self.integrations, self.renames, self.excludes
            ),
            gen.CS_SAMPLE / "ShopAuthorizationModel.cs": gen.generate_cs_auth(
                self.auth
            ),
            gen.CS_BENCH / "ShopAuthorizationModel.cs": gen.generate_cs_auth(self.auth),
            gen.JAVA / "ShopModel.java": gen.generate_java_model(
                self.models, self.integrations, self.renames, self.excludes
            ),
            gen.JAVA / "ShopAuthorizationModel.java": gen.generate_java_auth(
                self.auth, self.models
            ),
            gen.JAVA / "Domain.java": gen.generate_java_domain(
                self.models, self.renames
            ),
        }
        for name, model in self.models.items():
            expected[gen.JAVA / f"{name}Entity.java"] = gen.generate_java_entity(
                name, model, self.integrations[name], self.renames
            )
        for path, content in expected.items():
            self.assertEqual(path.read_text(encoding="utf-8"), content, str(path))


if __name__ == "__main__":
    unittest.main()
