#!/usr/bin/env python3
"""Writes access-write-vectors.json. Each case changes one thing in an accepted description."""

import copy
import json
from pathlib import Path

# Pinned so both languages must build the same canonical manifest text.
MANIFEST_FINGERPRINT = (
    "6da42efd75aa303c17f482dd8fd806dc10916ebf6bf548da27f618c4524132ab"
)


def column(node, name):
    return {"kind": "column", "node": node, "text": name}


def context(path):
    return {"kind": "context", "node": 0, "text": path}


def value(encoded):
    return {"kind": "value", "node": 0, "text": encoded}


def result(step, name):
    return {"kind": "result", "node": step, "text": name}


def compare(kind, left, right):
    return {"kind": kind, "left": left, "right": right}


def group(kind, *children):
    return {"kind": kind, "children": list(children)}


def tenant(step):
    return compare("eq", column(step, "tenant_id"), context("context.TenantId"))


def step(
    kind,
    obj,
    assignments=(),
    condition=None,
    rule=None,
    conflicts=(),
    returning=(),
    on_conflict=(),
):
    return {
        "kind": kind,
        "object": obj,
        "assignments": [list(x) for x in assignments],
        "onConflict": [list(x) for x in on_conflict],
        "condition": condition,
        "newValueRule": rule,
        "conflictColumns": list(conflicts),
        "returning": list(returning),
    }


binding = {
    "entities": [
        {
            "entity": 1,
            "object": "customer",
            "columns": [
                [11, "Id", "id"],
                [12, "TenantId", "tenant_id"],
                [13, "Status", "status"],
                [14, "Amount", "amount"],
            ],
        },
        {
            "entity": 2,
            "object": "order",
            "columns": [
                [21, "Id", "id"],
                [22, "TenantId", "tenant_id"],
                [23, "CustomerId", "customer_id"],
            ],
        },
    ],
    "relationships": [],
}

base = {
    "atomic": True,
    "objects": ["customer", "order"],
    "functions": [],
    "steps": [
        step(
            "create",
            "customer",
            [("tenant_id", value("|i:7")), ("status", value("|s|4:open"))],
            rule=tenant(0),
            returning=["id"],
        ),
        step(
            "create",
            "order",
            [("customer_id", result(0, "id")), ("tenant_id", value("|i:7"))],
            rule=tenant(1),
        ),
        step(
            "update",
            "customer",
            [("amount", value("|i:10"))],
            condition=group(
                "and", tenant(2), compare("eq", column(2, "status"), value("|s|4:open"))
            ),
            rule=tenant(2),
        ),
        step(
            "delete",
            "order",
            condition=group(
                "and", tenant(3), compare("eq", column(3, "id"), value("|i:5"))
            ),
        ),
        step(
            "upsert",
            "customer",
            [("id", value("|i:1")), ("status", value("|s|4:open"))],
            condition=tenant(4),
            rule=tenant(4),
            conflicts=["id"],
            on_conflict=[("status", value("|s|4:open"))],
        ),
    ],
}

cases = []


def case(name, expected, change=None, **extra):
    description = copy.deepcopy(base)
    if change:
        change(description)
    cases.append(
        {"name": name, "expected": expected, "description": description, **extra}
    )


def at(index, **changes):
    return lambda d: d["steps"][index].update(**changes)


case("matching description", "approved")
case(
    "conditions reordered",
    "approved",
    lambda d: d["steps"][2]["condition"]["children"].reverse(),
)
case(
    "assignments reordered",
    "approved",
    lambda d: d["steps"][0]["assignments"].reverse(),
)
case(
    "row rule removed from update",
    "access.predicate.mismatch",
    at(2, condition=compare("eq", column(2, "status"), value("|s|4:open"))),
)
case(
    "row rule removed from delete",
    "access.predicate.mismatch",
    at(3, condition=compare("eq", column(3, "id"), value("|i:5"))),
)
case("delete condition removed", "access.predicate.mismatch", at(3, condition=None))
case("upsert overwrites any row", "access.predicate.mismatch", at(4, condition=None))
case(
    "condition widened to or",
    "access.predicate.mismatch",
    lambda d: d["steps"][2]["condition"].update(kind="or"),
)
case("new-value rule removed", "access.predicate.mismatch", at(0, newValueRule=None))
case(
    "assigned value changed",
    "access.assignment.mismatch",
    lambda d: d["steps"][0]["assignments"][0].__setitem__(1, value("|i:8")),
)
case(
    "extra assignment",
    "access.assignment.mismatch",
    lambda d: d["steps"][2]["assignments"].append(["tenant_id", value("|i:8")]),
)
case(
    "assignment dropped",
    "access.assignment.mismatch",
    lambda d: d["steps"][0]["assignments"].pop(),
)
case(
    "assignment repeated",
    "access.assignment.mismatch",
    lambda d: d["steps"][0]["assignments"].__setitem__(
        1, d["steps"][0]["assignments"][0]
    ),
)
case(
    "earlier result replaced by a literal",
    "access.assignment.mismatch",
    lambda d: d["steps"][1]["assignments"][0].__setitem__(1, value("|i:1")),
)
case(
    "another column of an earlier result",
    "access.assignment.mismatch",
    lambda d: d["steps"][1]["assignments"][0].__setitem__(1, result(0, "tenant_id")),
)
case(
    "upsert changes another column of an existing row",
    "access.assignment.mismatch",
    lambda d: d["steps"][4]["onConflict"].append(["tenant_id", value("|i:8")]),
)
case(
    "upsert writes another value to an existing row",
    "access.assignment.mismatch",
    at(4, onConflict=[["status", value("|s|6:closed")]]),
)
case(
    "upsert leaves an existing row unchanged",
    "access.assignment.mismatch",
    at(4, onConflict=[]),
)
case(
    "on-conflict change on a create",
    "access.assignment.mismatch",
    at(0, onConflict=[["status", value("|s|4:open")]]),
)
case("update turned into delete", "access.operation", at(2, kind="delete"))
case(
    "write to another object", "access.object.undeclared", at(2, object="customer_all")
)
case("extra object", "access.object.undeclared", lambda d: d["objects"].append("audit"))
case("step dropped", "access.scope.mismatch", lambda d: d["steps"].pop())
case(
    "extra step",
    "access.scope.mismatch",
    lambda d: d["steps"].append(copy.deepcopy(d["steps"][3])),
)
case("batch not atomic", "access.atomicity", lambda d: d.update(atomic=False))
case(
    "conflict columns changed",
    "access.conflict.mismatch",
    at(4, conflictColumns=["status"]),
)
case(
    "extra returned column",
    "access.output.unauthorized",
    at(0, returning=["id", "status"]),
)
case("returned column dropped", "access.output.unauthorized", at(0, returning=[]))
case(
    "function call",
    "access.function.refused",
    lambda d: d["functions"].append("pg_read_file"),
)
case(
    "update without a filter", "access.manifest.unsupported", batch="unfiltered update"
)
case(
    "upsert without conflict columns",
    "access.manifest.unsupported",
    batch="upsert without conflict",
)
case("related-row rule", "access.manifest.unsupported", batch="related rule")
case(
    "unsupported guarantee",
    "access.capability.unsupported",
    capabilities={"predicates": "unsupported"},
)
case(
    "projection cannot be delegated",
    "access.capability.unsupported",
    capabilities={"projection": "delegated"},
    accept=["projection"],
)
case(
    "delegation not accepted",
    "access.capability.delegated",
    capabilities={"predicates": "delegated"},
)
case(
    "delegation accepted by the host",
    "approved",
    at(2, condition=None),
    capabilities={"predicates": "delegated"},
    accept=["predicates"],
)

document = {
    "contract": "foundgine-access-write-v1",
    "manifestFingerprint": MANIFEST_FINGERPRINT,
    "binding": binding,
    "cases": cases,
}
target = Path(__file__).resolve().parent.parent / "access-write-vectors.json"
target.write_text(json.dumps(document, indent=1) + "\n", encoding="utf-8")
