#!/usr/bin/env python3
"""Writes access-kit-scenarios.json: the scenarios every access inspector is run against.

Both technologies work against one authority, built by each language's test. In-memory artifacts are built by
name in the test. Document artifacts are data, so both languages inspect the same pipelines.
"""

import copy
import json
from pathlib import Path

TENANT = {"tenantId": {"$eq": {"$context": "context.TenantId"}}}
OPEN = {"status": {"$eq": "open"}}


def both(*parts):
    return {"$and": [copy.deepcopy(x) for x in parts]}


read = {
    "aggregate": "customer",
    "node": 1,
    "pipeline": [
        {"$match": both(TENANT, OPEN)},
        {
            "$lookup": {
                "from": "order",
                "localField": "_id",
                "foreignField": "customerId",
                "as": "n2",
                "pipeline": [{"$match": copy.deepcopy(TENANT)}],
            }
        },
        {"$unwind": {"path": "$n2", "preserveNullAndEmptyArrays": True}},
        {"$project": {"_id": 0, "c_id": "$_id", "o_id": "$n2._id"}},
    ],
}

write = {
    "transaction": True,
    "operations": [
        {
            "updateMany": "customer",
            "filter": both(TENANT, OPEN),
            "update": {"$set": {"amount": 10}},
            "validator": copy.deepcopy(TENANT),
            "returning": ["_id"],
        },
        {
            "insertOne": "order",
            "document": {"customerId": {"$result": [0, "_id"]}, "tenantId": 7},
            "validator": copy.deepcopy(TENANT),
        },
        {"deleteMany": "order", "filter": both(TENANT, {"_id": {"$eq": 5}})},
        {
            "upsertOne": "customer",
            "key": ["_id"],
            "insert": {"_id": 1, "tenantId": 7, "status": "open"},
            "onMatch": {"$set": {"tenantId": 7, "status": "open"}},
            "onMatchFilter": copy.deepcopy(TENANT),
            "validator": copy.deepcopy(TENANT),
        },
    ],
}


def cases(base, entries):
    result = []
    for name, expected, change in entries:
        artifact = copy.deepcopy(base)
        if change:
            change(artifact)
        result.append({"name": name, "expected": expected, "artifact": artifact})
    return result


def stage(index):
    return lambda a: a["pipeline"][index]


match, lookup, unwind, project = stage(0), stage(1), stage(2), stage(3)


def op(index):
    return lambda a: a["operations"][index]


update, insert, delete, upsert = op(0), op(1), op(2), op(3)

document_read = cases(
    read,
    [
        ("faithful pipeline", "approved", None),
        (
            "row rule removed",
            "access.predicate.mismatch",
            lambda a: match(a).update({"$match": copy.deepcopy(OPEN)}),
        ),
        (
            "child row rule removed",
            "access.predicate.mismatch",
            lambda a: lookup(a)["$lookup"].update(pipeline=[]),
        ),
        (
            "and turned into or",
            "access.predicate.mismatch",
            lambda a: match(a).update({"$match": {"$or": [TENANT, OPEN]}}),
        ),
        (
            "not equal that also matches missing fields",
            "access.unprovable",
            lambda a: match(a).update(
                {"$match": both(TENANT, {"status": {"$ne": "closed"}})}
            ),
        ),
        (
            "negation that also matches missing fields",
            "access.unprovable",
            lambda a: match(a).update({"$match": {"$nor": [TENANT]}}),
        ),
        (
            "server-side script",
            "access.function.refused",
            lambda a: a["pipeline"].insert(1, {"$match": {"$where": "true"}}),
        ),
        (
            "another collection joined",
            "access.object.undeclared",
            lambda a: lookup(a)["$lookup"].update({"from": "secrets"}),
        ),
        (
            "inner join instead of optional",
            "access.join.mismatch",
            lambda a: unwind(a)["$unwind"].update(preserveNullAndEmptyArrays=False),
        ),
        (
            "different join field",
            "access.join.mismatch",
            lambda a: lookup(a)["$lookup"].update(foreignField="_id"),
        ),
        (
            "id returned implicitly",
            "access.unprovable",
            lambda a: project(a)["$project"].pop("_id"),
        ),
        (
            "extra field returned",
            "access.output.unauthorized",
            lambda a: project(a)["$project"].update(leak="$status"),
        ),
        (
            "authorized field not returned",
            "access.output.missing",
            lambda a: project(a)["$project"].pop("o_id"),
        ),
        (
            "sorted by an unauthorized field",
            "access.order.unauthorized",
            lambda a: a["pipeline"].insert(1, {"$sort": {"tenantId": 1}}),
        ),
        (
            "unrequested limit",
            "access.page.mismatch",
            lambda a: a["pipeline"].insert(len(a["pipeline"]) - 1, {"$limit": 1}),
        ),
        (
            "unrequested skip",
            "access.page.mismatch",
            lambda a: a["pipeline"].insert(len(a["pipeline"]) - 1, {"$skip": 1}),
        ),
        (
            "results written to a collection",
            "access.unprovable",
            lambda a: a["pipeline"].append({"$out": "copy"}),
        ),
        (
            "unknown stage",
            "access.unprovable",
            lambda a: a["pipeline"].insert(0, {"$unionWith": "secrets"}),
        ),
    ],
)

document_write = cases(
    write,
    [
        ("faithful operations", "approved", None),
        (
            "update without its row rule",
            "access.predicate.mismatch",
            lambda a: update(a).update(filter=copy.deepcopy(OPEN)),
        ),
        (
            "delete without a filter",
            "access.predicate.mismatch",
            lambda a: delete(a).pop("filter"),
        ),
        (
            "validator removed",
            "access.predicate.mismatch",
            lambda a: insert(a).pop("validator"),
        ),
        (
            "value changed",
            "access.assignment.mismatch",
            lambda a: update(a)["update"]["$set"].update(amount=11),
        ),
        (
            "tenant moved on update",
            "access.assignment.mismatch",
            lambda a: update(a)["update"]["$set"].update(tenantId=8),
        ),
        (
            "upsert changes another field",
            "access.assignment.mismatch",
            lambda a: upsert(a)["onMatch"]["$set"].update(tenantId=8),
        ),
        (
            "upsert overwrites any document",
            "access.predicate.mismatch",
            lambda a: upsert(a).pop("onMatchFilter"),
        ),
        (
            "operator the inspector does not know",
            "access.unprovable",
            lambda a: update(a)["update"].update({"$inc": {"amount": 1}}),
        ),
        (
            "option the inspector does not know",
            "access.unprovable",
            lambda a: update(a).update(upsert=True),
        ),
        (
            "extra operation",
            "access.scope.mismatch",
            lambda a: a["operations"].append(copy.deepcopy(a["operations"][2])),
        ),
        (
            "batch outside a transaction",
            "access.atomicity",
            lambda a: a.update(transaction=False),
        ),
        (
            "write to another collection",
            "access.object.undeclared",
            lambda a: delete(a).update(deleteMany="audit"),
        ),
        (
            "extra field returned",
            "access.output.unauthorized",
            lambda a: update(a)["returning"].append("status"),
        ),
    ],
)


def memory(name, operation, expected):
    return {"name": name, "operation": operation, "expected": expected}


document = {
    "contract": "foundgine-access-kit-v1",
    "documentRead": document_read,
    "documentWrite": document_write,
    "memory": [
        memory("faithful", "read", "approved"),
        memory("row rule removed", "read", "access.predicate.mismatch"),
        memory("child row rule removed", "read", "access.predicate.mismatch"),
        memory("filter removed", "read", "access.predicate.mismatch"),
        memory("extra field returned", "read", "access.output.unauthorized"),
        memory("optional relationship", "read", "access.join.mismatch"),
        memory("filter on a child", "read", "access.predicate.mismatch"),
        memory("relationship filter", "read", "access.unprovable"),
        memory("faithful", "write", "approved"),
        memory("delete row rule removed", "write", "access.predicate.mismatch"),
        # Without its row rule, the engine would also leave the new-value rule unchecked.
        memory("update row rule removed", "write", "access.unprovable"),
        memory("value changed", "write", "access.assignment.mismatch"),
        memory("extra operation", "write", "access.scope.mismatch"),
        memory("upsert with a filter", "write", "access.predicate.mismatch"),
        memory("new-value rule the engine would skip", "write", "access.unprovable"),
        memory("relationship filter", "write", "access.unprovable"),
    ],
}
target = Path(__file__).resolve().parent.parent / "access-kit-scenarios.json"
target.write_text(json.dumps(document, indent=1) + "\n", encoding="utf-8")
