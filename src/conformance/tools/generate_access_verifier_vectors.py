#!/usr/bin/env python3
"""Writes access-verifier-vectors.json. Each case changes one thing in an accepted description."""

import copy
import json
from pathlib import Path


def column(node, name):
    return {"kind": "column", "node": node, "text": name}


def context(path):
    return {"kind": "context", "node": 0, "text": path}


def value(encoded):
    return {"kind": "value", "node": 0, "text": encoded}


def compare(kind, left, right):
    return {"kind": kind, "left": left, "right": right}


def group(kind, *children):
    return {"kind": kind, "children": list(children)}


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
            "columns": [[21, "Id", "id"], [22, "TenantId", "tenant_id"]],
        },
    ],
    "relationships": [
        {
            "relationship": 7,
            "parentColumn": "id",
            "childColumn": "customer_id",
            "optional": True,
        }
    ],
}

tenant1 = compare("eq", column(1, "tenant_id"), context("context.TenantId"))
tenant2 = compare("eq", column(2, "tenant_id"), context("context.TenantId"))
status = compare("eq", column(1, "status"), value("|s|4:open"))
amount = compare("gt", column(1, "amount"), value("|i:5"))

base = {
    "operation": "read",
    "objects": ["customer", "order"],
    "functions": [],
    "scopes": [
        {
            "node": 1,
            "parent": None,
            "object": "customer",
            "join": "root",
            "predicate": group("and", tenant1, group("and", status, amount)),
            "orderedBy": [{"column": "id", "descending": False}],
        },
        {
            "node": 2,
            "parent": 1,
            "object": "order",
            "join": "left-outer",
            "parentColumn": "id",
            "childColumn": "customer_id",
            "predicate": tenant2,
            "orderedBy": [],
        },
    ],
    "outputs": [
        {"name": "c_id", "node": 1, "column": "id"},
        {"name": "o_id", "node": 2, "column": "id"},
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


def root(d):
    return d["scopes"][0]


def child(d):
    return d["scopes"][1]


case("matching description", "approved")
case(
    "conditions reordered and flattened",
    "approved",
    lambda d: root(d).update(predicate=group("and", amount, tenant1, status)),
)
case(
    "row rule removed",
    "access.predicate.mismatch",
    lambda d: root(d).update(predicate=group("and", status, amount)),
)
case(
    "child row rule removed",
    "access.predicate.mismatch",
    lambda d: child(d).update(predicate=None),
)
case(
    "and turned into or",
    "access.predicate.mismatch",
    lambda d: root(d).update(
        predicate=group("or", tenant1, group("and", status, amount))
    ),
)
case(
    "negated row rule",
    "access.predicate.mismatch",
    lambda d: child(d).update(predicate=group("not", tenant2)),
)
case(
    "context value replaced by a literal",
    "access.predicate.mismatch",
    lambda d: child(d).update(
        predicate=compare("eq", column(2, "tenant_id"), value("|i:7"))
    ),
)
case(
    "condition moved to another node",
    "access.predicate.mismatch",
    lambda d: child(d).update(predicate=tenant1),
)
case(
    "extra object", "access.object.undeclared", lambda d: d["objects"].append("secret")
)
case(
    "different object for a node",
    "access.object.undeclared",
    lambda d: root(d).update(object="customer_all"),
)
case(
    "inner join instead of optional",
    "access.join.mismatch",
    lambda d: child(d).update(join="inner"),
)
case(
    "different join column",
    "access.join.mismatch",
    lambda d: child(d).update(childColumn="id"),
)
case("scope dropped", "access.scope.mismatch", lambda d: d["scopes"].pop())
case(
    "extra output column",
    "access.output.unauthorized",
    lambda d: d["outputs"].append({"name": "c_status", "node": 1, "column": "status"}),
)
case(
    "authorized field not returned",
    "access.output.missing",
    lambda d: d["outputs"].pop(),
)
case(
    "ordered by an unauthorized column",
    "access.order.unauthorized",
    lambda d: root(d).update(orderedBy=[{"column": "tenant_id", "descending": False}]),
)
case(
    "sort direction changed",
    "access.order.mismatch",
    lambda d: root(d).update(orderedBy=[{"column": "id", "descending": True}]),
)
case("sort removed", "access.order.mismatch", lambda d: root(d).update(orderedBy=[]))
case(
    "sort added on a child",
    "access.order.mismatch",
    lambda d: child(d).update(orderedBy=[{"column": "id", "descending": False}]),
)
case(
    "unrequested limit",
    "access.page.mismatch",
    lambda d: d.update(limit=context("foundgine.pagination.limit")),
)
case(
    "function call",
    "access.function.refused",
    lambda d: d["functions"].append("pg_read_file"),
)
case("write operation", "access.operation", lambda d: d.update(operation="delete"))
case(
    "unsupported guarantee",
    "access.capability.unsupported",
    capabilities={"predicates": "unsupported"},
)
case(
    "delegation not accepted",
    "access.capability.delegated",
    capabilities={"predicates": "delegated"},
)
case(
    "delegation accepted by the host",
    "approved",
    lambda d: root(d).update(predicate=None),
    capabilities={"predicates": "delegated"},
    accept=["predicates"],
)
case(
    "objects cannot be delegated",
    "access.capability.unsupported",
    capabilities={"objects": "delegated"},
    accept=["objects"],
)

# Dispatch cases: the manifest holds the page, and EnsureApproved sees the context that will be bound.
LIMIT, OFFSET = "foundgine.pagination.limit", "foundgine.pagination.offset"
dispatch = [
    {
        "name": name,
        "limit": limit,
        "offset": offset,
        "values": values,
        "expected": expected,
    }
    for name, limit, offset, values, expected in [
        ("authorized limit", 10, None, {LIMIT: 10}, "approved"),
        ("larger limit", 10, None, {LIMIT: 1000}, "access.page.mismatch"),
        ("smaller limit", 10, None, {LIMIT: 9}, "access.page.mismatch"),
        ("missing limit", 10, None, {}, "access.page.mismatch"),
        ("fractional limit", 10, None, {LIMIT: 10.4}, "access.page.mismatch"),
        ("text limit", 10, None, {LIMIT: "10"}, "access.page.mismatch"),
        ("authorized offset", 10, 20, {LIMIT: 10, OFFSET: 20}, "approved"),
        ("changed offset", 10, 20, {LIMIT: 10, OFFSET: 0}, "access.page.mismatch"),
        ("missing offset", 10, 20, {LIMIT: 10}, "access.page.mismatch"),
    ]
]

document = {
    "contract": "foundgine-access-verifier-v1",
    "binding": binding,
    "cases": cases,
    "dispatch": dispatch,
}
target = Path(__file__).resolve().parent.parent / "access-verifier-vectors.json"
target.write_text(json.dumps(document, indent=1) + "\n", encoding="utf-8")
