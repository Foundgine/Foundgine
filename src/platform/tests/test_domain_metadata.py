"""Domain metadata generation and workflow-level weighted lexical grounding."""

import unittest
import sys
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from support import compile_supply, compile_with, model, integration, contract
from foundgine_platform.domain_metadata import ground_workflow_requirements
from foundgine_platform.contracts import SchemaRegistry
from foundgine_platform.schema_validation import SchemaValidators


API_VERSION = "foundgine.io/v1"


class DomainMetadataCompilation(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.result = compile_supply()
        if not cls.result.ok:
            raise AssertionError(cls.result.diagnostics.sorted())
        cls.domains = cls.result.artifacts["services/intent-domain-metadata.v1.json"][
            "entries"
        ]

    def test_metadata_is_generated_for_each_domain(self):
        self.assertIn("Foundgine.Samples.SupplyChain", self.domains)
        metadata = self.domains["Foundgine.Samples.SupplyChain"]
        self.assertEqual("foundgine.intent-domain-metadata.v1", metadata["schema"])
        self.assertEqual(64, len(metadata["fingerprint"]))
        self.assertTrue(metadata["models"])
        self.assertTrue(metadata["services"])

    def test_alias_weights_are_normalized_and_keep_source_percent(self):
        metadata = self.domains["Foundgine.Samples.SupplyChain"]
        service = next(
            x for x in metadata["services"] if x["name"] == "supplier-risk-review"
        )
        alias = next(x for x in service["aliases"] if x["value"] == "supplier risk")
        self.assertEqual(0.8, alias["weight"])
        self.assertEqual(80, alias["weightPercent"])

    def test_workflow_is_published_as_semantic_subworkflow(self):
        metadata = self.domains["Foundgine.Samples.SupplyChain"]
        workflow = next(
            x for x in metadata["subworkflows"] if x["name"] == "supplier-risk-review"
        )
        self.assertIn("supplier-risk-review", workflow["services"])
        self.assertGreaterEqual(len(workflow["models"]), 5)
        self.assertTrue(workflow["intentExamples"])

    def test_model_property_alias_weights_are_published(self):
        order = model(
            "Sales",
            "Order",
            [
                {"name": "Id", "type": "int32"},
                {
                    "name": "OrderNumber",
                    "type": "string",
                    "aliases": ["order reference"],
                    "aliasWeights": {"order reference": 100},
                },
            ],
            aliases=["customer purchase"],
            aliasWeights={"customer purchase": 90},
        )

        source = integration(
            model="Sales.Order@v1",
            propertyMappings={"Id": "id", "OrderNumber": "order_no"},
        )

        result = compile_with(order, source, examples=True)
        self.assertTrue(result.ok, result.diagnostics.sorted())

        metadata = result.artifacts["services/intent-domain-metadata.v1.json"][
            "entries"
        ]["Sales"]

        entity = next(x for x in metadata["models"] if x["name"] == "Order")
        self.assertEqual(0.9, entity["aliases"][0]["weight"])

        field = next(x for x in entity["fields"] if x["name"] == "OrderNumber")
        self.assertEqual(1.0, field["aliases"][0]["weight"])

    def test_cross_domain_service_and_subworkflow_are_published_to_each_domain(self):
        customer = model(
            "CRM",
            "Customer",
            [{"name": "Id", "type": "int32"}],
            identity=["Id"],
        )
        sales_order = model(
            "ERP",
            "SalesOrder",
            [{"name": "Id", "type": "int32"}],
            identity=["Id"],
        )

        crm = integration(
            "crm-customers",
            model="CRM.Customer@v1",
            propertyMappings={"Id": "id"},
        )
        erp = integration(
            "erp-orders",
            model="ERP.SalesOrder@v1",
            propertyMappings={"Id": "id"},
        )

        workflow = contract(
            "Workflow",
            "cross-domain-fulfilment",
            {
                "description": (
                    "Resolve a customer and retrieve the related sales order "
                    "across CRM and ERP."
                ),
                "intent": {
                    "examples": ["Fulfil the customer's order across CRM and ERP."],
                    "terms": ["cross-domain order fulfilment"],
                    "aliasWeights": {"cross-domain order fulfilment": 100},
                },
                "steps": [
                    {
                        "id": "customer",
                        "operation": "read",
                        "model": "CRM.Customer@v1",
                        "integration": "crm-customers",
                        "capability": "query",
                        "select": ["Id"],
                    },
                    {
                        "id": "order",
                        "operation": "read",
                        "model": "ERP.SalesOrder@v1",
                        "integration": "erp-orders",
                        "capability": "query",
                        "select": ["Id"],
                        "after": ["customer"],
                    },
                ],
            },
        )

        service = contract(
            "Service",
            "cross-domain-fulfilment",
            {
                "description": "Fulfil a customer order across CRM and ERP.",
                "intent": {
                    "examples": ["Fulfil an order for a customer."],
                    "terms": ["order fulfilment"],
                },
                "capabilities": ["query"],
                "implementation": {
                    "type": "workflow",
                    "workflow": "cross-domain-fulfilment",
                },
            },
        )

        result = compile_with(
            customer,
            sales_order,
            crm,
            erp,
            workflow,
            service,
            examples=True,
        )
        self.assertTrue(result.ok, result.diagnostics.sorted())

        entries = result.artifacts["services/intent-domain-metadata.v1.json"]["entries"]

        for domain in ("CRM", "ERP"):
            self.assertIn(
                "cross-domain-fulfilment",
                [x["name"] for x in entries[domain]["services"]],
            )

            subworkflow = next(
                x
                for x in entries[domain]["subworkflows"]
                if x["name"] == "cross-domain-fulfilment"
            )

            self.assertEqual(
                {"CRM", "ERP"},
                {x["domain"] for x in subworkflow["models"]},
            )

    def test_workflow_grounder_ranks_alias_weight_and_reports_evidence(self):
        result = ground_workflow_requirements(
            ["supplier risk"],
            list(self.domains.values()),
        )
        requirement = result["requirements"][0]

        self.assertEqual("candidate", requirement["status"])
        self.assertEqual("service", requirement["candidates"][0]["kind"])
        self.assertEqual(
            "supplier-risk-review",
            requirement["candidates"][0]["name"],
        )
        self.assertIn("alias", requirement["candidates"][0]["evidence"])

    def test_generated_domain_metadata_matches_its_wire_schema(self):
        registry = SchemaRegistry()
        schema_id = (
            "https://foundgine.io/schemas/platform/v1/services/"
            "intent-domain-metadata.v1.schema.json"
        )

        errors = SchemaValidators(registry.schemas).errors(
            schema_id,
            self.domains["Foundgine.Samples.SupplyChain"],
        )
        self.assertEqual([], errors)

    def test_activity_envelope_matches_wire_schema(self):
        registry = SchemaRegistry()
        schema_id = (
            "https://foundgine.io/schemas/platform/v1/services/"
            "activity-metadata-envelope.v1.schema.json"
        )

        metadata = self.domains["Foundgine.Samples.SupplyChain"]
        service = metadata["services"][0]

        envelope = {
            "schema": "foundgine.activity-metadata-envelope.v1",
            "integration": "supplier-v1-db",
            "domain": metadata["domain"],
            "domainMetadata": {
                "fingerprint": metadata["fingerprint"],
                "metadataVersion": metadata["metadataVersion"],
                "endpoint": "/.well-known/foundgine/domain-metadata",
            },
            "contracts": {
                "models": [{"name": "Supplier", "version": "v1"}],
                "services": [
                    {
                        "name": service["name"],
                        "version": service["version"],
                    }
                ],
                "subworkflows": [
                    {
                        "name": "supplier-risk-review",
                        "version": "1.0.0",
                    }
                ],
            },
            "result": {"supplier": "Northwind"},
            "evidence": {
                "name": "supplier-risk-review-result",
                "version": "1.0.0",
            },
        }

        errors = SchemaValidators(registry.schemas).errors(
            schema_id,
            envelope,
        )
        self.assertEqual([], errors)

    def test_grounder_does_not_invent_candidate_for_unmatched_requirement(self):
        result = ground_workflow_requirements(
            ["teleport moonbase"],
            list(self.domains.values()),
        )
        self.assertEqual("unmatched", result["requirements"][0]["status"])
        self.assertFalse(result["complete"])


if __name__ == "__main__":
    unittest.main()
