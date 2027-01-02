"""Business rules become hooks; a rule the generator does not understand stops it instead of being skipped."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

import yaml

CODEGEN = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(CODEGEN))
import generate_hooks  # noqa: E402

DATA = {
    "models": [
        {
            "name": "Parent",
            "properties": [
                {"name": "Id", "type": "int32"},
                {"name": "State", "type": "string"},
            ],
            "semantic": {},
        },
        {
            "name": "Child",
            "properties": [
                {"name": "Id", "type": "int32"},
                {"name": "ParentId", "type": "int32"},
            ],
            "semantic": {
                "relationships": [
                    {
                        "target": "Parent",
                        "cardinality": "one",
                        "sourceProperty": "ParentId",
                    }
                ]
            },
        },
    ]
}
RULE = {"entity": "Child", "when": ["create"], "code": "no", "message": "No."}


def generate(**rule):
    return generate_hooks.business_rules(
        DATA, {"Child"}, {"schemaVersion": 1, "rules": [{**RULE, **rule}]}
    )


class HookRules(unittest.TestCase):
    def test_a_rule_becomes_a_hook(self):
        code = generate(forbid=["ParentId"])
        self.assertIn("ChildAsync", code)
        self.assertIn('Refuse("no", "No.")', code)

    def test_a_parent_rule_reads_the_related_entity(self):
        code = generate(parent={"via": "ParentId", "has": {"State": "Open"}})
        self.assertIn(
            'ParentHasAsync(change, "Child", "ParentId", "Parent", "State", "Open", ct)',
            code,
        )

    def test_mistakes_stop_generation(self):
        for rule in (
            {},  # no check
            {"forbid": ["Nope"]},
            {"forbid": []},
            {"forbidden": ["Id"]},
            {"equals": {"Id": "one"}},  # wrong type
            {"where": {"Id": "*"}},  # where on create
            {"forbid": ["Id"], "entity": "Parent"},  # no role may change it
            {"forbid": ["Id"], "when": ["upsert"]},
            {"parent": {"via": "Id", "has": {"State": "Open"}}},
        ):
            with self.subTest(rule=rule), self.assertRaises(SystemExit):
                generate(**rule)

    def test_a_repeated_key_stops_generation(self):
        with self.assertRaises(SystemExit):
            yaml.load(
                "{forbid: [Id], forbid: [ParentId]}", Loader=generate_hooks.UniqueKeys
            )


if __name__ == "__main__":
    unittest.main()
