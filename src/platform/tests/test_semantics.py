"""Relationships/correlation, vocabulary, workflow mapping, semantic composition and stitching, plus the YAML v1
include/semantic/integration import they rely on. Baseline: the supply-chain YAML sample."""

import json
import tempfile
import unittest
from pathlib import Path

from support import (
    OUTPUT,
    SUPPLY_EXAMPLES,
    compile_supply,
    compile_with,
    contract,
    model,
    mutated,
)

from foundgine_platform.compiler import compile_platform
from foundgine_platform.composition import check_stitching_model

SC = "Foundgine.Samples.SupplyChain"
WORKFLOW = SUPPLY_EXAMPLES / "workflows" / "supplier-risk-review.yaml"
COMPOSITION = SUPPLY_EXAMPLES / "semantic" / "supply-chain-composition.yaml"
ID = {"name": "Id", "type": "int32", "classification": "identifier"}
BASE = compile_supply()  # read-only, compiled once


def codes(result):
    return result.diagnostics.error_codes()


def art(result, path):
    return result.artifacts[path]


class V1Import(unittest.TestCase):
    def test_includes_models_assets_and_bound_integrations(self):
        self.assertTrue(BASE.ok, BASE.diagnostics.sorted())
        r = BASE.registries
        self.assertEqual(len({id(c) for c in r.models.values()}), 18)
        self.assertEqual(len(r.integrations), 18)
        binding = art(BASE, "integrations/integration-manifest.v1.json")["entries"][
            "purchase-order-v1-db"
        ]
        self.assertEqual(
            binding["connection"]["secretRef"], "secrets/supplychain-postgres"
        )
        self.assertEqual(binding["connection"]["target"], "public.purchase_orders")
        columns = {
            m["sourceProperty"]: m["target"]["name"] for m in binding["mappings"]
        }
        self.assertEqual(
            columns,
            {
                "Id": "id",
                "SupplierId": "supplier_id",
                "ExpectedArrival": "expected_arrival",
            },
        )

    def test_unversioned_target_with_several_versions_defaults_with_warning(self):
        warnings = [
            w
            for w in BASE.diagnostics.items
            if w.code == "IMPORT_TARGET_VERSION_DEFAULTED"
        ]
        self.assertEqual(len(warnings), 1)
        self.assertIn("componentProduct", warnings[0].location)
        edge = next(
            e
            for e in art(BASE, "relationships/relationship-graph.v1.json")["edges"]
            if e["name"] == "componentProduct"
        )
        self.assertEqual(edge["to"], f"{SC}.Product@v2")

    def _config(self, tmp, root, files):
        for name, text in files.items():
            Path(tmp, name).write_text(text)
        return compile_platform([], v1_bound_configs=[Path(tmp, root)])

    def test_include_cycle_missing_file_and_nonlist_section(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = self._config(
                tmp,
                "a.yaml",
                {"a.yaml": "include: [b.yaml]\n", "b.yaml": "include: [a.yaml]\n"},
            )
            self.assertIn("V1_FILE_INVALID", codes(r))
            r = self._config(tmp, "a.yaml", {"a.yaml": "include: [nope.yaml]\n"})
            self.assertIn("V1_FILE_INVALID", codes(r))
            r = self._config(
                tmp,
                "a.yaml",
                {"a.yaml": "include: [b.yaml]\n", "b.yaml": "domain: {name: X}\n"},
            )
            self.assertIn("V1_FILE_INVALID", codes(r))

    def test_unknown_asset_unsupported_kind_and_skipped_integration(self):
        root = (
            "schemaVersion: 1\ndomain: {name: D, namespace: D, version: v1}\nassets:\n"
            "- {id: db, kind: postgres, connectionStringRef: secrets/db}\n- {id: odd, kind: oracle, connectionStringRef: secrets/o}\n"
            "models:\n- {name: M, version: v1, properties: [{name: Id, type: int32, classification: identifier}]}\n"
            "integrations:\n- {id: i1, kind: db, model: M@v1, db: {connectionRef: nope, table: m}}\n"
            "- {id: i2, kind: db, model: M@v1, db: {connectionRef: odd, table: m}}\n"
            "- {id: i3, kind: db, model: Z@v1, db: {connectionRef: db, table: m}}\n"
            "- {id: i4, kind: api, model: M@v1}\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            r = self._config(tmp, "r.yaml", {"r.yaml": root})
        self.assertEqual(
            codes(r),
            {
                "IMPORT_ASSET_UNKNOWN",
                "IMPORT_ASSET_KIND_UNSUPPORTED",
                "IMPORT_MODEL_UNKNOWN",
            },
        )
        self.assertIn("IMPORT_INTEGRATION_SKIPPED", r.diagnostics.codes())


class Relationships(unittest.TestCase):
    def test_graph_inverses_and_correlation_groups(self):
        graph = art(BASE, "relationships/relationship-graph.v1.json")
        edges = {(e["from"].split(".")[-1], e["name"]): e for e in graph["edges"]}
        lines = edges[("PurchaseOrder@v1", "lines")]
        self.assertEqual(
            (lines["inverse"], lines["cardinality"]), ("purchaseOrder", "many")
        )
        self.assertEqual(
            edges[("PurchaseOrderLine@v1", "purchaseOrder")]["inverse"], "lines"
        )
        self.assertIsNone(edges[("PurchaseOrder@v1", "shipments")]["inverse"])
        groups = art(BASE, "relationships/correlation-keys.v1.json")["groups"]
        po = next(g for g in groups if g["id"] == f"{SC}.PurchaseOrder@v1.Id")
        self.assertEqual(
            {(m["model"].split(".")[-1], m["property"]) for m in po["members"]},
            {
                ("PurchaseOrder@v1", "Id"),
                ("PurchaseOrderLine@v1", "PurchaseOrderId"),
                ("Shipment@v1", "PurchaseOrderId"),
            },
        )
        self.assertEqual(po["type"], "int32")

    def _rel(self, **change):
        rel = {
            "name": "kids",
            "target": "Kid@v1",
            "cardinality": "many",
            "sourceProperty": "Id",
            "targetProperty": "ParentId",
        }
        rel.update(change)
        kid_props = [ID, {"name": "ParentId", "type": "int32"}]
        return compile_with(
            model("T", "Parent", [ID], [rel]), model("T", "Kid", kid_props)
        )

    def test_valid_relationship_compiles(self):
        self.assertTrue(self._rel().ok)

    def test_relationship_errors(self):
        self.assertIn("RELATIONSHIP_TARGET_UNKNOWN", codes(self._rel(target="Nope@v1")))
        no_join = compile_with(
            model(
                "T",
                "Parent",
                [ID],
                [
                    {
                        "name": "kids",
                        "target": "Kid@v1",
                        "cardinality": "many",
                        "sourceProperty": "Id",
                    }
                ],
            ),
            model("T", "Kid", [ID]),
        )
        self.assertIn("RELATIONSHIP_JOIN_MISSING", codes(no_join))
        self.assertIn(
            "RELATIONSHIP_PROPERTY_UNKNOWN", codes(self._rel(sourceProperty="Missing"))
        )
        self.assertIn(
            "RELATIONSHIP_PROPERTY_UNKNOWN", codes(self._rel(targetProperty="Missing"))
        )
        self.assertIn("RELATIONSHIP_NAME_COLLISION", codes(self._rel(name="Id")))

    def test_key_type_mismatch_duplicate_and_non_unique_one(self):
        bad = compile_with(
            model(
                "T",
                "Parent",
                [{"name": "Id", "type": "string"}],
                [
                    {
                        "name": "kids",
                        "target": "Kid@v1",
                        "cardinality": "many",
                        "sourceProperty": "Id",
                        "targetProperty": "ParentId",
                    }
                ],
            ),
            model("T", "Kid", [ID, {"name": "ParentId", "type": "int32"}]),
        )
        self.assertIn("RELATIONSHIP_KEY_TYPE_MISMATCH", codes(bad))
        rel = {
            "name": "kids",
            "target": "Kid@v1",
            "cardinality": "many",
            "sourceProperty": "Id",
            "targetProperty": "ParentId",
        }
        dup = compile_with(
            model("T", "Parent", [ID], [rel, dict(rel)]),
            model("T", "Kid", [ID, {"name": "ParentId", "type": "int32"}]),
        )
        self.assertIn("RELATIONSHIP_DUPLICATE", codes(dup))
        one = self._rel(cardinality="one")
        self.assertTrue(one.ok)
        self.assertIn("RELATIONSHIP_TARGET_NOT_UNIQUE", one.diagnostics.codes())


class Vocabulary(unittest.TestCase):
    def vocab(self):
        return art(BASE, f"vocabulary/{SC.lower()}.vocabulary.v1.json")

    def entity(self, name, version="v1"):
        return next(
            e
            for e in self.vocab()["entities"]
            if (e["name"], e["version"]) == (name, version)
        )

    def test_internal_fields_aliases_and_relationships(self):
        po = self.entity("PurchaseOrder")
        self.assertEqual(
            (po["fields"], po["internalFields"], po["key"]),
            (["ExpectedArrival", "Id"], ["SupplierId"], "Id"),
        )
        self.assertEqual(
            {a["alias"]: a["weight"] for a in po["aliases"]},
            {"PO": 100, "POs": 95, "Buy": 90, "Buys": 85},
        )
        supplier = next(r for r in po["relationships"] if r["name"] == "supplier")
        self.assertEqual(
            (supplier["cardinality"], supplier["target"], supplier["aliases"]),
            ("ONE", "Supplier", [{"alias": "vendor", "weight": 85}]),
        )
        self.assertNotIn("sourceProperty", supplier)  # join keys stay in the graph
        self.assertEqual(
            {a["alias"]: a["weight"] for a in self.entity("Product", "v2")["aliases"]},
            {"Item": 80, "Item2": 80, "Goods": 80},
        )  # list aliases get the default weight

    def test_sensitive_fields_are_internal_unless_opted_in(self):
        props = [
            ID,
            {"name": "Email", "type": "string", "classification": "personal"},
            {
                "name": "Phone",
                "type": "string",
                "classification": "personal",
                "semantic": True,
            },
            {"name": "Note", "type": "string", "semantic": False},
        ]
        r = compile_with(model("V", "Person", props))
        e = art(r, "vocabulary/v.vocabulary.v1.json")["entities"][0]
        self.assertEqual(
            (e["fields"], e["internalFields"]), (["Id", "Phone"], ["Email", "Note"])
        )

    def test_alias_errors_and_warnings(self):
        self.assertIn(
            "VOCABULARY_ALIAS_DUPLICATE",
            codes(
                compile_with(
                    model("V", "A", [ID], aliases=["Thing"], aliasWeights={"thing": 90})
                )
            ),
        )
        two = compile_with(
            model("V", "A", [ID], aliases=["Thing"]),
            model("V", "B", [ID], aliases=["thing"]),
        )
        self.assertTrue(two.ok)
        self.assertIn("VOCABULARY_ALIAS_AMBIGUOUS", two.diagnostics.codes())
        weighted = compile_with(
            model("V", "A", [ID], aliasWeights={"Thing": 90}),
            model("V", "B", [ID], aliasWeights={"Thing": 50}),
        )
        self.assertNotIn("VOCABULARY_ALIAS_AMBIGUOUS", weighted.diagnostics.codes())
        shadow = compile_with(
            model("V", "A", [ID], aliases=["B"]), model("V", "B", [ID])
        )
        self.assertIn("VOCABULARY_ALIAS_SHADOWS_ENTITY", shadow.diagnostics.codes())

    def test_missing_key_warns(self):
        r = compile_with(model("V", "Keyless", [{"name": "Name", "type": "string"}]))
        self.assertIn("VOCABULARY_KEY_MISSING", r.diagnostics.codes())


class Workflows(unittest.TestCase):
    def test_supplier_risk_review_compiles_to_waves(self):
        wf = art(BASE, "workflows/workflow-mappings.v1.json")["entries"][
            "supplier-risk-review"
        ]
        self.assertEqual(
            wf["waves"],
            [
                ["supplier"],
                ["certifications", "incidents", "purchase-orders"],
                ["order-lines", "shipments"],
            ],
        )
        steps = {s["id"]: s for s in wf["steps"]}
        self.assertEqual(
            steps["order-lines"]["via"],
            {
                "from": "purchase-orders",
                "relationship": "lines",
                "cardinality": "many",
                "parentProperty": "Id",
                "childProperty": "PurchaseOrderId",
            },
        )
        self.assertEqual(
            steps["supplier"]["integration"], "supplier-v1-db"
        )  # the only binding of the model
        self.assertEqual(
            steps["shipments"]["requiredClaims"],
            ["supplychain.logistics.read", "supplychain.read"],
        )
        self.assertEqual(steps["supplier"]["select"], ["Country", "Id", "Name"])
        self.assertEqual(
            wf["input"], {"name": "supplier-risk-review-request", "version": "1.0.0"}
        )
        self.assertEqual(steps["supplier"]["inputBindings"], {"Name": "supplierName"})
        self.assertIn("Id", steps["supplier"]["joinFields"])
        self.assertIn("SupplierId", steps["purchase-orders"]["joinFields"])
        self.assertIn("Id", steps["purchase-orders"]["joinFields"])

    def run_change(self, change):
        return compile_supply(mutated(WORKFLOW, change, "probe"))

    def step(self, spec, step_id):
        return next(s for s in spec["steps"] if s["id"] == step_id)

    def test_step_errors(self):
        def edit(step_id, **kv):
            return lambda spec: self.step(spec, step_id).update(kv)

        cases = {
            "WORKFLOW_MODEL_UNKNOWN": edit("supplier", model="Nope@v1"),
            "WORKFLOW_CAPABILITY_UNKNOWN": edit("supplier", capability="telepathy"),
            "WORKFLOW_INTEGRATION_UNKNOWN": edit("supplier", integration="nope"),
            "WORKFLOW_INTEGRATION_MODEL_MISMATCH": edit(
                "supplier", integration="shipment-v1-db"
            ),
            "WORKFLOW_CAPABILITY_UNSUPPORTED": edit(
                "supplier", capability="vector_search", integration="supplier-v1-db"
            ),
            "WORKFLOW_INTEGRATION_UNBOUND": edit(
                "supplier",
                model="Foundgine.Samples.SupplyChain.Supplier@v1",
                capability="vector_search",
            ),
            "WORKFLOW_SELECT_UNKNOWN": edit("purchase-orders", select=["Nope"]),
            "WORKFLOW_SELECT_NOT_READABLE": edit(
                "purchase-orders", select=["SupplierId"]
            ),
            "WORKFLOW_AFTER_UNKNOWN": edit("supplier", after=["ghost"]),
            "WORKFLOW_VIA_UNKNOWN_STEP": edit(
                "incidents", via={"from": "ghost", "relationship": "incidents"}
            ),
            "WORKFLOW_VIA_RELATIONSHIP_UNKNOWN": edit(
                "incidents", via={"from": "supplier", "relationship": "nope"}
            ),
            "WORKFLOW_VIA_TARGET_MISMATCH": edit(
                "incidents", via={"from": "supplier", "relationship": "purchaseOrders"}
            ),
            "WORKFLOW_FILTER_FIELD_UNKNOWN": edit(
                "supplier", where={"NotAField": {"input": "supplierName"}}
            ),
            "WORKFLOW_FILTER_INPUT_FIELD_UNKNOWN": edit(
                "supplier", where={"Name": {"input": "ghost"}}
            ),
        }
        for code, change in cases.items():
            with self.subTest(code):
                result = self.run_change(change)
                self.assertIn(code, codes(result))

    def test_duplicate_step_and_cycle(self):
        dup = self.run_change(lambda s: s["steps"].append(dict(s["steps"][0])))
        self.assertIn("WORKFLOW_STEP_DUPLICATE", codes(dup))

        def cycle(spec):
            self.step(spec, "supplier")["after"] = ["order-lines"]

        self.assertIn("WORKFLOW_CYCLE", codes(self.run_change(cycle)))

    def test_ambiguous_integration(self):
        twin = """
        apiVersion: foundgine.io/v1
        kind: Integration
        metadata: {name: supplier-twin, version: 1.0.0}
        spec:
          integrationKind: database
          model: Foundgine.Samples.SupplyChain.Supplier@v1
          protocol: {name: postgresql-wire, version: "3.0"}
          provider: {name: postgresql, version: "16"}
          capabilities: [query]
          connection: {secretRef: secrets/other, target: public.suppliers_copy}
          propertyMappings: {Id: id, Name: name, Country: country, TenantId: tenant_id}
        """
        self.assertIn("WORKFLOW_INTEGRATION_AMBIGUOUS", codes(compile_supply(twin)))


class Composition(unittest.TestCase):
    def comp(self):
        return art(BASE, "semantic/compositions.v1.json")["entries"]["supply-chain"]

    def test_compiled_composition(self):
        c = self.comp()
        link = next(l for l in c["links"] if l["name"] == "supplier-purchase-orders")
        self.assertEqual(
            (link["cardinality"], link["sourceProperty"], link["targetProperty"]),
            ("many", "Id", "SupplierId"),
        )
        fulfilment = next(
            x for x in c["concepts"] if x["name"] == "supplier-fulfilment"
        )
        self.assertEqual(
            fulfilment["waves"],
            [["supplier"], ["certifications", "orders"], ["lines", "shipments"]],
        )
        trace = next(x for x in c["concepts"] if x["name"] == "line-trace")
        order = trace["fragments"][1]
        self.assertTrue(order["join"]["internal"])  # PurchaseOrderId is semantic: false
        self.assertEqual(order["join"]["parentProperty"], "PurchaseOrderId")
        self.assertEqual(c["limits"]["maxListValues"], 50)

    def run_change(self, change):
        return compile_supply(mutated(COMPOSITION, change, "probe"))

    def concept(self, spec, name):
        return next(c for c in spec["concepts"] if c["name"] == name)

    def fragment(self, spec, concept, fid):
        return next(
            f for f in self.concept(spec, concept)["fragments"] if f["id"] == fid
        )

    def test_reference_errors(self):
        def sub(spec, **kv):
            self.concept(spec, "supplier-fulfilment")["subject"].update(kv)

        cases = {
            "COMPOSITION_DOMAIN_UNKNOWN": lambda s: s["domains"][0].update(
                modelDomain="Nope"
            ),
            "COMPOSITION_ENTITY_UNKNOWN": lambda s: sub(s, entity="Nope"),
            "COMPOSITION_ENTITY_AMBIGUOUS": lambda s: s["links"][-1]["from"].pop(
                "version"
            ),
            "COMPOSITION_FIELD_NOT_READABLE": lambda s: sub(s, selectedBy="SupplierId"),
            "COMPOSITION_RELATIONSHIP_UNKNOWN": lambda s: s["links"][0].update(
                relationship="nope"
            ),
            "COMPOSITION_LINK_DUPLICATE": lambda s: s["links"].append(
                dict(s["links"][0])
            ),
            "COMPOSITION_CONCEPT_DUPLICATE": lambda s: s["concepts"].append(
                dict(s["concepts"][0])
            ),
        }
        for code, change in cases.items():
            with self.subTest(code):
                self.assertIn(code, codes(self.run_change(change)))

    def test_fragment_errors(self):
        def frag(cid, fid, **kv):
            return lambda s: self.fragment(s, cid, fid).update(kv)

        F = "supplier-fulfilment"
        cases = {
            "COMPOSITION_LIST_LIMIT": frag(F, "orders", take=51),
            "COMPOSITION_BIND_INVALID": lambda s: self.fragment(s, F, "lines").pop(
                "bind"
            ),
            "COMPOSITION_LINK_MISSING": lambda s: self.fragment(s, F, "lines").pop(
                "link"
            ),
            "COMPOSITION_LINK_UNKNOWN": frag(F, "lines", link="ghost"),
            "COMPOSITION_LINK_TARGET_MISMATCH": frag(
                F, "lines", link="purchase-order-shipments"
            ),
            "COMPOSITION_LINK_SOURCE_MISMATCH": frag(F, "lines", after=["supplier"]),
            "COMPOSITION_PARENT_MISSING": frag(F, "lines", after=[]),
            "COMPOSITION_AFTER_INVALID": frag(F, "lines", after=["orders", "ghost"]),
            "COMPOSITION_FIRST_FRAGMENT": frag(F, "supplier", entity="PurchaseOrder"),
            "COMPOSITION_FIELD_NOT_READABLE": frag(F, "orders", select=["SupplierId"]),
        }
        for code, change in cases.items():
            with self.subTest(code):
                self.assertIn(code, codes(self.run_change(change)))

    def test_fragment_duplicate_and_limit(self):
        def dup(s):
            fragments = self.concept(s, "supplier-fulfilment")["fragments"]
            fragments.append(dict(fragments[1]))

        self.assertIn("COMPOSITION_FRAGMENT_DUPLICATE", codes(self.run_change(dup)))

        def many(s):
            fragments = self.concept(s, "supplier-fulfilment")["fragments"]
            for i in range(5):
                fragments.append({**fragments[1], "id": f"extra-{i}"})

        self.assertIn("COMPOSITION_FRAGMENT_LIMIT", codes(self.run_change(many)))

    def test_link_into_unregistered_domain(self):
        models = (
            model(
                "A",
                "X",
                [ID],
                [
                    {
                        "name": "ys",
                        "target": "B.Y@v1",
                        "cardinality": "many",
                        "sourceProperty": "Id",
                        "targetProperty": "XId",
                    }
                ],
            ),
            model("B", "Y", [ID, {"name": "XId", "type": "int32"}]),
        )
        spec = {
            "domains": [{"name": "a", "modelDomain": "A"}],
            "links": [
                {
                    "name": "x-ys",
                    "from": {"domain": "a", "entity": "X"},
                    "relationship": "ys",
                }
            ],
            "concepts": [
                {
                    "name": "c",
                    "subject": {
                        "domain": "a",
                        "entity": "X",
                        "field": "Id",
                        "selectedBy": "Id",
                    },
                    "anchors": [{"domain": "a", "entity": "X"}],
                    "fragments": [
                        {"id": "x", "domain": "a", "entity": "X", "select": ["Id"]}
                    ],
                }
            ],
        }
        r = compile_with(*models, contract("Composition", "cross", spec))
        self.assertEqual(codes(r), {"COMPOSITION_LINK_DOMAIN_UNREGISTERED"})
        spec["domains"].append({"name": "b", "modelDomain": "B"})
        self.assertTrue(
            compile_with(*models, contract("Composition", "cross", spec)).ok
        )


class Stitching(unittest.TestCase):
    def model(self):
        return json.loads(
            json.dumps(
                art(BASE, "stitching/stitching-model.v1.json")["entries"][
                    "supply-chain"
                ]
            )
        )

    def test_fingerprint_and_embedded_vocabulary(self):
        m = self.model()
        self.assertEqual(m["schema"], "foundgine.stitching-model.v1")
        self.assertEqual(list(m["vocabularies"]), [SC])
        self.assertEqual(check_stitching_model(m), [])

    def test_tampering_is_detected(self):
        m = self.model()
        m["composition"]["concepts"][0]["fragments"][0]["select"] = ["SupplierId"]
        found = {code for code, _ in check_stitching_model(m)}
        self.assertEqual(found, {"STITCHING_FINGERPRINT", "STITCHING_REFERENCE"})

    def test_deterministic_across_compiles(self):
        again = compile_supply()
        self.assertEqual(BASE.render(), again.render())
        self.assertEqual(art(BASE, "manifest.v1.json")["passesNotYetImplemented"], [])


class Committed(unittest.TestCase):
    def test_supply_chain_artifacts_are_current(self):
        generated = OUTPUT / "supply-chain" / "platform"
        rendered = BASE.render()
        on_disk = {
            p.relative_to(generated).as_posix() for p in generated.rglob("*.json")
        }
        self.assertEqual(on_disk, set(rendered))
        for relative, data in rendered.items():
            self.assertEqual(
                (generated / relative).read_bytes(),
                data,
                f"{relative} is stale; run run.sh --regenerate",
            )


if __name__ == "__main__":
    unittest.main()
