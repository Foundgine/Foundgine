"""Reference stitching executor against an in-memory supply-chain dataset."""

import copy
import json
import unittest

from test_semantics import BASE, SC, art

from foundgine_platform.composition import stitching_model
from foundgine_platform.stitching_runtime import StitchingError, execute

DATA = {
    "Supplier": [{"Id": 1}, {"Id": 2}],
    "SupplierCertification": [{"Id": 10, "SupplierId": 1}],
    "PurchaseOrder": [
        {"Id": 100, "SupplierId": 1},
        {"Id": 101, "SupplierId": 1},
        {"Id": 200, "SupplierId": 2},
    ],
    "PurchaseOrderLine": [
        {"Id": 1000, "PurchaseOrderId": 100, "ProductId": 7},
        {"Id": 1001, "PurchaseOrderId": 101, "ProductId": 8},
    ],
    "Shipment": [{"Id": 500, "PurchaseOrderId": 100}],
}


class Fetcher:
    def __init__(self, data=DATA):
        self.data, self.calls = data, []

    def __call__(self, entity, select, filters, take):
        self.calls.append((entity, select, filters, take))
        name = entity.split(".")[-1].split("@")[0]
        rows = self.data.get(name, [])
        for field, value in filters.items():
            rows = [
                r
                for r in rows
                if (r[field] in value if isinstance(value, list) else r[field] == value)
            ]
        return [{k: v for k, v in r.items() if k in select} for r in rows]


def model():
    return copy.deepcopy(
        art(BASE, "stitching/stitching-model.v1.json")["entries"]["supply-chain"]
    )


class Executor(unittest.TestCase):
    def test_supplier_fulfilment_binds_single_and_map(self):
        fetch = Fetcher()
        out = execute(model(), "supplier-fulfilment", 1, fetch)
        self.assertEqual(out["fragments"]["orders"], [{"Id": 100}, {"Id": 101}])
        self.assertEqual(out["fragments"]["lines"], [{"Id": 1000}, {"Id": 1001}])
        self.assertEqual(out["fragments"]["shipments"], [{"Id": 500}])
        self.assertEqual(out["fragments"]["certifications"], [{"Id": 10}])
        self.assertTrue(out["anchored"])
        lines_call = next(
            c for c in fetch.calls if c[0].endswith("PurchaseOrderLine@v1")
        )
        self.assertEqual(
            lines_call[2], {"PurchaseOrderId": [100, 101]}
        )  # map bind: distinct parent values

    def test_internal_join_key_is_fetched_but_never_returned(self):
        fetch = Fetcher()
        out = execute(model(), "line-trace", 1000, fetch)
        self.assertEqual(
            out["fragments"], {"line": [{"Id": 1000}], "order": [{"Id": 100}]}
        )
        line_select = next(
            c for c in fetch.calls if c[0].endswith("PurchaseOrderLine@v1")
        )[1]
        self.assertIn("PurchaseOrderId", line_select)  # needed for the join, internal

    def test_no_parent_rows_skips_children(self):
        fetch = Fetcher()
        out = execute(model(), "supplier-fulfilment", 99, fetch)
        self.assertEqual(out["fragments"]["orders"], [])
        self.assertFalse(out["anchored"])
        self.assertEqual(len(fetch.calls), 1)  # only the subject fetch ran

    def test_take_caps_fetches(self):
        class Greedy(Fetcher):
            def __call__(self, entity, select, filters, take):
                super().__call__(entity, select, filters, take)
                return [{"Id": i, "SupplierId": 1} for i in range(take + 5)]

        out = execute(model(), "supplier-fulfilment", 1, Greedy())
        self.assertEqual(len(out["fragments"]["supplier"]), 1)

    def refingerprinted(self, **take):
        """A model whose composition bypasses the compile-time rules but carries a valid fingerprint."""
        m = model()
        concept = next(
            c
            for c in m["composition"]["concepts"]
            if c["name"] == "supplier-fulfilment"
        )
        for fid, value in take.items():
            next(f for f in concept["fragments"] if f["id"] == fid)["take"] = value
        return stitching_model(m["composition"], m["vocabularies"])

    def test_single_bind_with_many_parent_rows_fails(self):
        data = {**DATA, "Supplier": [{"Id": 1}, {"Id": 1}]}
        with self.assertRaises(StitchingError) as raised:
            execute(
                self.refingerprinted(supplier=2),
                "supplier-fulfilment",
                1,
                Fetcher(data),
            )
        self.assertEqual(raised.exception.code, "STITCHING_BIND_SINGLE")

    def test_list_limit_is_enforced_even_if_the_model_allows_more(self):
        data = {
            **DATA,
            "PurchaseOrder": [{"Id": i, "SupplierId": 1} for i in range(60)],
        }
        with self.assertRaises(StitchingError) as raised:
            execute(
                self.refingerprinted(orders=60), "supplier-fulfilment", 1, Fetcher(data)
            )
        self.assertEqual(raised.exception.code, "STITCHING_LIST_LIMIT")

    def test_tampered_model_is_rejected_before_any_fetch(self):
        m, fetch = model(), Fetcher()
        next(
            c
            for c in m["composition"]["concepts"]
            if c["name"] == "supplier-fulfilment"
        )["fragments"][1]["take"] = 60
        with self.assertRaises(StitchingError) as raised:
            execute(m, "supplier-fulfilment", 1, fetch)
        self.assertEqual(raised.exception.code, "STITCHING_FINGERPRINT")
        self.assertEqual(fetch.calls, [])

    def test_unknown_concept(self):
        with self.assertRaises(StitchingError) as raised:
            execute(model(), "nope", 1, Fetcher())
        self.assertEqual(raised.exception.code, "STITCHING_CONCEPT_UNKNOWN")


if __name__ == "__main__":
    unittest.main()
