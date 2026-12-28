"""Business service contracts compile independently from protocol endpoints."""

import unittest
import sys
from pathlib import Path

TESTS_DIR = Path(__file__).resolve().parent
if str(TESTS_DIR) not in sys.path:
    sys.path.insert(0, str(TESTS_DIR))

from support import compile_supply, compile_with, contract


class ServiceCompilation(unittest.TestCase):
    def test_supply_chain_service_examples_compile(self):
        result = compile_supply()
        self.assertTrue(result.ok, result.diagnostics.sorted())
        entries = result.artifacts["services/service-manifest.v1.json"]["entries"]
        self.assertEqual(
            {"inventory-replenishment", "supplier-risk-review"}, set(entries)
        )

    def test_workflow_backed_service_compiles_and_is_emitted(self):
        service = contract(
            "Service",
            "supplier-risk-review",
            {
                "description": "Review supplier risk across certifications, incidents and fulfilment.",
                "intent": {
                    "examples": ["Assess supplier risk for Northwind."],
                    "terms": ["supplier risk"],
                },
                "input": {"name": "supplier-risk-review-request", "version": "1.0.0"},
                "output": {"name": "supplier-risk-review-result", "version": "1.0.0"},
                "capabilities": ["query"],
                "requiredClaims": ["supplychain.read"],
                "implementation": {
                    "type": "workflow",
                    "workflow": "supplier-risk-review",
                },
            },
        )
        workflow = contract(
            "Workflow",
            "supplier-risk-review",
            {
                "description": "Review the product catalog as a workflow example.",
                "input": {"name": "supplier-risk-review-request", "version": "1.0.0"},
                "steps": [
                    {
                        "id": "products",
                        "operation": "read",
                        "model": "Catalog.Product@v1",
                        "integration": "product-database",
                        "capability": "query",
                        "select": ["Id", "Sku"],
                    }
                ],
            },
        )
        evidence_in = contract(
            "Evidence",
            "supplier-risk-review-request",
            {
                "fields": [
                    {"name": "supplierCode", "type": "string", "required": True}
                ],
            },
        )
        evidence_out = contract(
            "Evidence",
            "supplier-risk-review-result",
            {
                "fields": [
                    {"name": "supplierName", "type": "string", "required": True}
                ],
            },
        )
        result = compile_with(
            service, workflow, evidence_in, evidence_out, examples=True
        )
        self.assertTrue(result.ok, result.diagnostics.sorted())
        compiled = result.artifacts["services/service-manifest.v1.json"]["entries"][
            "supplier-risk-review"
        ]
        self.assertEqual("workflow", compiled["implementation"]["type"])
        self.assertEqual(["query"], compiled["capabilities"])
        self.assertEqual("supplierCode", compiled["input"]["fields"][0]["name"])

    def test_workflow_backed_service_rejects_input_contract_mismatch(self):
        service = contract(
            "Service",
            "supplier-risk-review",
            {
                "description": "Review supplier risk.",
                "intent": {"examples": ["Review supplier risk."]},
                "input": {"name": "supplier-risk-review-request", "version": "1.0.0"},
                "capabilities": ["query"],
                "implementation": {
                    "type": "workflow",
                    "workflow": "supplier-risk-review",
                },
            },
        )
        workflow = contract(
            "Workflow",
            "supplier-risk-review",
            {
                "description": "Review suppliers.",
                "steps": [
                    {
                        "id": "products",
                        "operation": "read",
                        "model": "Catalog.Product@v1",
                        "integration": "product-database",
                        "capability": "query",
                        "select": ["Id", "Sku"],
                    }
                ],
            },
        )
        result = compile_with(service, workflow, examples=True)
        self.assertIn(
            "SERVICE_WORKFLOW_INPUT_MISMATCH", result.diagnostics.error_codes()
        )

    def test_host_service_compiles_without_becoming_an_api_endpoint(self):
        service = contract(
            "Service",
            "inventory-replenishment",
            {
                "description": "Calculate replenishment requirements and coordinate stock restoration.",
                "domain": "Catalog",
                "intent": {"examples": ["Replenish products below safety stock."]},
                "capabilities": ["query", "mutation", "transaction"],
                "implementation": {
                    "type": "host",
                    "handler": "InventoryReplenishmentService",
                },
            },
        )
        result = compile_with(service, examples=True)
        self.assertTrue(result.ok, result.diagnostics.sorted())
        compiled = result.artifacts["services/service-manifest.v1.json"]["entries"][
            "inventory-replenishment"
        ]
        self.assertEqual("host", compiled["implementation"]["type"])

    def test_unknown_capability_is_rejected(self):
        service = contract(
            "Service",
            "bad-service",
            {
                "description": "Invalid service.",
                "intent": {"examples": ["Do something invalid."]},
                "capabilities": ["ghost"],
                "implementation": {"type": "host", "handler": "InvalidService"},
            },
        )
        result = compile_with(service, examples=True)
        self.assertIn("SERVICE_CAPABILITY_UNKNOWN", result.diagnostics.error_codes())

    def test_unknown_evidence_contract_is_rejected(self):
        service = contract(
            "Service",
            "missing-evidence-service",
            {
                "description": "Service with an unresolved input contract.",
                "intent": {"examples": ["Run a service with missing input evidence."]},
                "input": {"name": "missing-request", "version": "1.0.0"},
                "capabilities": ["query"],
                "implementation": {"type": "host", "handler": "MissingEvidenceService"},
            },
        )
        result = compile_with(service, examples=True)
        self.assertIn("SERVICE_EVIDENCE_UNKNOWN", result.diagnostics.error_codes())

    def test_unknown_workflow_is_rejected(self):
        service = contract(
            "Service",
            "bad-workflow-service",
            {
                "description": "Invalid workflow service.",
                "intent": {"examples": ["Run an unknown process."]},
                "capabilities": ["query"],
                "implementation": {"type": "workflow", "workflow": "missing-workflow"},
            },
        )
        result = compile_with(service, examples=True)
        self.assertIn("SERVICE_WORKFLOW_UNKNOWN", result.diagnostics.error_codes())


if __name__ == "__main__":
    unittest.main()
