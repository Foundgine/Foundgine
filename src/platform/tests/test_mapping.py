"""Property mapping, validation and transformation (spec 13; acceptance 23: property mapping)."""

import unittest

from support import PRODUCT_MODEL, compile_with, integration

from foundgine_platform.mapping import blocking, map_record

UUID = "6f1c2c84-3a52-4a8b-9c1e-1e2b8d7a9f00"


def mappings_for(snippet):
    result = compile_with(PRODUCT_MODEL, snippet)
    assert result.ok, result.diagnostics.sorted()
    return result.artifacts["mappings/property-mappings.v1.json"]["entries"]["probe"][
        "mappings"
    ]


class CompileTimeMapping(unittest.TestCase):
    def test_shorthand_and_expanded_normalize_identically(self):
        short = mappings_for(
            integration(propertyMappings={"Id": "id", "Sku": "sku", "Name": "name"})
        )
        expanded = mappings_for(
            integration(
                propertyMappings=[
                    {
                        "sourceProperty": "Name",
                        "target": {"type": "column", "name": "name"},
                    },
                    {
                        "sourceProperty": "Id",
                        "target": {"type": "column", "name": "id"},
                    },
                    {
                        "sourceProperty": "Sku",
                        "target": {"type": "column", "name": "sku"},
                    },
                ]
            )
        )
        self.assertEqual(short, expanded)

    def test_logical_and_physical_targets(self):
        snippet = integration(
            propertyMappings=[
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id"}},
                {
                    "sourceProperty": "Sku",
                    "target": {"type": "vectorMetadata", "name": "meta.sku"},
                },
                {
                    "sourceProperty": "Name",
                    "target": {"type": "graphProperty", "name": "name"},
                },
            ]
        )
        self.assertEqual(
            {m["target"]["type"] for m in mappings_for(snippet)},
            {"column", "vectorMetadata", "graphProperty"},
        )

    def test_model_constraints_cannot_be_weakened(self):
        loose = integration(
            propertyMappings=[
                {
                    "sourceProperty": "Id",
                    "target": {"type": "column", "name": "id"},
                    "nullable": True,
                },
                {
                    "sourceProperty": "Sku",
                    "target": {"type": "column", "name": "sku"},
                    "validation": {"maxLength": 64},
                },
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                    "required": False,
                },
            ]
        )
        errors = [
            d
            for d in compile_with(PRODUCT_MODEL, loose).diagnostics.errors
            if d.code == "MAPPING_WEAKENS_MODEL"
        ]
        self.assertEqual(len(errors), 3)
        tight = integration(
            propertyMappings=[
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id"}},
                {
                    "sourceProperty": "Sku",
                    "target": {"type": "column", "name": "sku"},
                    "validation": {"maxLength": 16},
                },
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                },
                {
                    "sourceProperty": "Price",
                    "target": {"type": "column", "name": "price"},
                    "required": True,
                    "nullable": False,
                },
            ]
        )
        mapped = {m["sourceProperty"]: m for m in mappings_for(tight)}
        self.assertTrue(mapped["Price"]["required"])
        self.assertFalse(mapped["Price"]["nullable"])

    def test_invalid_mappings_produce_structured_diagnostics(self):
        cases = {
            "MAPPING_SOURCE_UNKNOWN": {
                "Id": "id",
                "Sku": "sku",
                "Name": "name",
                "Colour": "colour",
            },
            "MAPPING_TARGET_DUPLICATE": {"Id": "id", "Sku": "x", "Name": "x"},
            "MAPPING_REQUIRED_UNMAPPED": {"Id": "id", "Sku": "sku"},
            "MAPPING_TARGET_TYPE": [
                {
                    "sourceProperty": "Id",
                    "target": {"type": "messageField", "name": "id"},
                },
                {"sourceProperty": "Sku", "target": {"type": "column", "name": "sku"}},
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                },
            ],
            "MAPPING_PATTERN_UNSAFE": [
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id"}},
                {
                    "sourceProperty": "Sku",
                    "target": {"type": "column", "name": "sku"},
                    "validation": {"pattern": "^(a+)+$"},
                },
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                },
            ],
            "MAPPING_PATTERN_INVALID": [
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id"}},
                {
                    "sourceProperty": "Sku",
                    "target": {"type": "column", "name": "sku"},
                    "validation": {"pattern": "([A-Z"},
                },
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                },
            ],
            "MAPPING_TRANSFORM_TYPE": [
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id"}},
                {"sourceProperty": "Sku", "target": {"type": "column", "name": "sku"}},
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                },
                {
                    "sourceProperty": "Price",
                    "target": {"type": "column", "name": "p"},
                    "transform": {"trim": True},
                },
            ],
            "MAPPING_SOURCE_DUPLICATE": [
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id"}},
                {"sourceProperty": "Id", "target": {"type": "column", "name": "id2"}},
                {"sourceProperty": "Sku", "target": {"type": "column", "name": "sku"}},
                {
                    "sourceProperty": "Name",
                    "target": {"type": "column", "name": "name"},
                },
            ],
        }
        for code, mappings in cases.items():
            with self.subTest(code=code):
                result = compile_with(
                    PRODUCT_MODEL, integration(propertyMappings=mappings)
                )
                self.assertIn(
                    code, result.diagnostics.error_codes(), result.diagnostics.sorted()
                )

    def test_executable_mapping_expressions_are_not_accepted(self):
        snippet = integration(
            propertyMappings=[
                {
                    "sourceProperty": "Id",
                    "target": {"type": "column", "name": "id"},
                    "transform": {"script": "__import__('os').system('id')"},
                }
            ]
        )
        self.assertIn(
            "SCHEMA_VIOLATION",
            compile_with(PRODUCT_MODEL, snippet).diagnostics.error_codes(),
        )


class RuntimeMapping(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mappings = mappings_for(
            integration(
                propertyMappings=[
                    {
                        "sourceProperty": "Id",
                        "target": {"type": "column", "name": "product_id"},
                    },
                    {
                        "sourceProperty": "Sku",
                        "target": {"type": "column", "name": "sku"},
                        "validation": {"maxLength": 8},
                        "transform": {
                            "trim": True,
                            "normalize": "NFC",
                            "case": "upper",
                        },
                    },
                    {
                        "sourceProperty": "Name",
                        "target": {"type": "column", "name": "name"},
                    },
                    {
                        "sourceProperty": "Description",
                        "target": {"type": "column", "name": "description"},
                    },
                    {
                        "sourceProperty": "Price",
                        "target": {"type": "column", "name": "price"},
                        "default": 0,
                    },
                ]
            )
        )

    def test_valid_record_is_mapped_and_transformed(self):
        out, violations = map_record(
            self.mappings,
            {"Id": UUID, "Sku": "  ab-12 ", "Name": "Mug", "Description": None},
        )
        self.assertEqual(violations, [])
        self.assertEqual(
            out,
            {
                "product_id": UUID,
                "sku": "AB-12",
                "name": "Mug",
                "description": None,
                "price": 0,
            },
        )

    def test_required_null_type_and_pattern_codes(self):
        _, v = map_record(self.mappings, {"Sku": "x", "Name": None, "Price": "free"})
        codes = {(x["code"], x["property"]) for x in v}
        self.assertLessEqual(
            {
                ("PROPERTY_REQUIRED", "Id"),
                ("PROPERTY_NULL_NOT_ALLOWED", "Name"),
                ("PROPERTY_TYPE_MISMATCH", "Price"),
                ("PROPERTY_PATTERN_MISMATCH", "Sku"),
                ("PROPERTY_MIN_LENGTH", "Sku"),
            },
            codes,
        )
        _, v = map_record(
            self.mappings, {"Id": UUID, "Sku": "AB-1", "Name": "x", "Price": -1}
        )
        self.assertIn("PROPERTY_MINIMUM", {x["code"] for x in v})

    def test_validation_modes(self):
        record = {
            "Id": UUID,
            "Sku": "ABCDEFGHIJ",
            "Name": "Mug",
        }  # model allows 32, integration tightens to 8
        _, strict = map_record(self.mappings, record, "strict")
        self.assertEqual(
            [x["code"] for x in blocking(strict, "strict")], ["PROPERTY_MAX_LENGTH"]
        )
        out, observe = map_record(self.mappings, record, "observe")
        self.assertEqual(blocking(observe, "observe"), [])
        self.assertEqual(
            [x["code"] for x in observe], ["PROPERTY_MAX_LENGTH"]
        )  # reported, not blocking
        self.assertEqual(out["sku"], "ABCDEFGHIJ")
        _, off = map_record(self.mappings, record, "off")
        self.assertEqual(off, [])

    def test_mandatory_model_constraints_survive_every_mode(self):
        record = {"Id": "not-a-uuid", "Sku": "A" * 40, "Name": "Mug"}
        for mode in ("strict", "observe", "off"):
            _, v = map_record(self.mappings, record, mode)
            codes = {x["code"] for x in blocking(v, mode)}
            self.assertIn("PROPERTY_TYPE_MISMATCH", codes, mode)
            self.assertIn("PROPERTY_MAX_LENGTH", codes, mode)

    def test_unmapped_input_is_reported(self):
        _, v = map_record(
            self.mappings, {"Id": UUID, "Sku": "ABC", "Name": "x", "Colour": "red"}
        )
        self.assertEqual(
            [(x["code"], x["property"]) for x in v],
            [("PROPERTY_MAPPING_MISSING", "Colour")],
        )


if __name__ == "__main__":
    unittest.main()
