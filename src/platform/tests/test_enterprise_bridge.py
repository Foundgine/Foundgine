"""The enterprise CRM/ERP YAML, compiled by the platform, must agree with the committed enterprise vocabularies on
entity names, keys, aliases (with weights) and relationships. Fields are not compared: the enterprise vocabularies also
draw readable fields from C#/Java persistence metadata, which the platform does not read."""

import json
import unittest
from pathlib import Path

from support import PLATFORM, compile_with, contract, model

from foundgine_platform.compiler import compile_platform

ENTERPRISE = PLATFORM.parent / "enterprise"
CRM = ENTERPRISE / "crm/src/Crm.Api/Configuration/crm.yaml"
ERP = ENTERPRISE / "erp/src/main/resources/foundgine/erp.yaml"
ENTERPRISE_FIXTURES_AVAILABLE = CRM.is_file() and ERP.is_file()
RESULT = (
    compile_platform([], v1_configs=[CRM, ERP])
    if ENTERPRISE_FIXTURES_AVAILABLE
    else None
)
ID = {"name": "Id", "type": "int32", "classification": "identifier"}


def rels(entity):
    return [(r["name"], r["target"], r["cardinality"]) for r in entity["relationships"]]


class EnterpriseBridge(unittest.TestCase):
    def test_crm_and_erp_compile_together_despite_both_declaring_customer(self):
        self.assertTrue(RESULT.ok, RESULT.diagnostics.sorted())
        self.assertEqual(
            RESULT.registries.ambiguous_models["Customer@v1"],
            ["Foundgine.Enterprise.CRM", "Foundgine.Enterprise.ERP"],
        )

    def test_vocabularies_agree_with_enterprise_contracts(self):
        for domain, short in (
            ("Foundgine.Enterprise.CRM", "crm"),
            ("Foundgine.Enterprise.ERP", "erp"),
        ):
            mine = {
                e["name"]: e
                for e in RESULT.artifacts[
                    f"vocabulary/{domain.lower()}.vocabulary.v1.json"
                ]["entities"]
            }
            enterprise = json.loads(
                (
                    ENTERPRISE / "contracts/semantic" / f"{short}.vocabulary.v1.json"
                ).read_text(encoding="utf-8")
            )["entities"]
            self.assertEqual(set(mine), {e["name"] for e in enterprise}, short)
            for e in enterprise:
                with self.subTest(domain=short, entity=e["name"]):
                    self.assertEqual(mine[e["name"]]["key"], e["key"])
                    self.assertEqual(mine[e["name"]]["aliases"], e["aliases"])
                    self.assertEqual(rels(mine[e["name"]]), rels(e))


EnterpriseBridge = unittest.skipUnless(
    ENTERPRISE_FIXTURES_AVAILABLE,
    "enterprise CRM/ERP source fixtures are not included in this repository checkout",
)(EnterpriseBridge)


class AmbiguousIdentity(unittest.TestCase):
    def pair(self, *extra):
        return compile_with(model("A", "Item", [ID]), model("B", "Item", [ID]), *extra)

    def test_unqualified_identity_is_ambiguous_across_domains(self):
        r = self.pair()
        self.assertTrue(r.ok)
        self.assertNotIn("Item@v1", r.registries.models)
        self.assertIn("A.Item@v1", r.registries.models)

    def test_integration_by_unqualified_name_explains_the_ambiguity(self):
        from support import integration

        r = self.pair(integration(model="Item@v1", propertyMappings={"Id": "id"}))
        self.assertIn("MODEL_UNKNOWN", r.diagnostics.error_codes())
        self.assertIn("qualify it as", "".join(d.message for d in r.diagnostics.errors))
        self.assertTrue(
            self.pair(integration(model="A.Item@v1", propertyMappings={"Id": "id"})).ok
        )

    def test_relationship_resolves_inside_its_own_domain_and_cross_domain_needs_qualification(
        self,
    ):
        rel = {
            "name": "items",
            "cardinality": "many",
            "sourceProperty": "Id",
            "targetProperty": "Id",
        }
        same = compile_with(
            model("A", "Owner", [ID], [{**rel, "target": "Item@v1"}]),
            model("A", "Item", [ID]),
            model("B", "Item", [ID]),
        )
        self.assertTrue(same.ok, same.diagnostics.sorted())
        edge = same.artifacts["relationships/relationship-graph.v1.json"]["edges"][0]
        self.assertEqual(edge["to"], "A.Item@v1")
        cross = compile_with(
            model("C", "Owner", [ID], [{**rel, "target": "Item@v1"}]),
            model("A", "Item", [ID]),
            model("B", "Item", [ID]),
        )
        self.assertIn("RELATIONSHIP_TARGET_UNKNOWN", cross.diagnostics.error_codes())
        self.assertIn(
            "several domains", "".join(d.message for d in cross.diagnostics.errors)
        )

    def test_same_domain_duplicate_is_still_an_error(self):
        r = compile_with(
            model("A", "Item", [ID]),
            contract(
                "Model",
                "a-item-again",
                {"domain": "A", "name": "Item", "version": "v1", "properties": [ID]},
            ),
        )
        self.assertIn("REGISTRY_DUPLICATE", r.diagnostics.error_codes())


if __name__ == "__main__":
    unittest.main()
