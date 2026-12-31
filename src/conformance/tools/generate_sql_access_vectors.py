#!/usr/bin/env python3
"""Writes sql-access-inspector-vectors.json: command texts both SQL access inspectors must judge alike.

The authority is one read: customers with status "open" and their orders, both limited to the caller's tenant.
"""

import json
from pathlib import Path

SELECT = 'SELECT "t1"."id" AS "__fg_1_Id", "t2"."id" AS "__fg_2_Id"'
FROM = ' FROM "sales"."customer" "t1"'
ON = ' INNER JOIN "order" "t2" ON "t1"."id" = "t2"."customer_id"'
FILTER = '"t1"."status" = @p0'
ROOT_RULE = '(("t1"."tenant_id" = @auth0))'
CHILD_RULE = '(("t2"."tenant_id" = @auth1))'
WHERE = f" WHERE (({FILTER}) AND {ROOT_RULE}) AND {CHILD_RULE}"
BASE = SELECT + FROM + ON + WHERE
LEFT_ON = ' LEFT JOIN "order" "t2" ON "t1"."id" = "t2"."customer_id" AND (("t2"."tenant_id" = @auth0))'
LEFT_WHERE = f' WHERE ({FILTER}) AND (("t1"."tenant_id" = @auth1))'
LEFT = SELECT + FROM + LEFT_ON + LEFT_WHERE

PARAMETERS = [
    {"name": "p0", "value": "open"},
    {"name": "auth0", "context": "context.TenantId"},
    {"name": "auth1", "context": "context.TenantId"},
]
LIMIT = {"name": "__fg_limit", "context": "foundgine.pagination.limit"}
OFFSET = {"name": "__fg_offset", "context": "foundgine.pagination.offset"}
COLUMNS = [
    {"result": "__fg_1_Id", "node": 1, "entity": 1, "field": 11, "column": "id"},
    {"result": "__fg_2_Id", "node": 2, "entity": 2, "field": 21, "column": "id"},
]

cases = []


def case(
    name,
    expected,
    sql,
    parameters=None,
    columns=None,
    dialect="postgresql",
    optional=False,
    authority="plain",
):
    cases.append(
        {
            "name": name,
            "expected": expected,
            "dialect": dialect,
            "optional": optional,
            "authority": authority,
            "sql": sql,
            "parameters": PARAMETERS if parameters is None else parameters,
            "columns": COLUMNS if columns is None else columns,
        }
    )


def changed(old, new, base=BASE):
    assert old in base, old
    return base.replace(old, new, 1)


case("inner join", "approved", BASE)
case(
    "conditions in another order",
    "approved",
    SELECT + FROM + ON + f" WHERE {CHILD_RULE} AND {ROOT_RULE} AND {FILTER}",
)
case(
    "child rule in the inner join",
    "approved",
    SELECT + FROM + ON + f" AND {CHILD_RULE} WHERE ({FILTER}) AND {ROOT_RULE}",
)
case("optional join", "approved", LEFT, optional=True)

SORT = ' ORDER BY "t1"."status" DESC'
KEY = ', "t1"."id" ASC'
PAGE = " LIMIT @__fg_limit"
SKIP = " OFFSET @__fg_offset"


def paged(name, expected, suffix, extra, authority="sorted", dialect="postgresql"):
    case(
        name,
        expected,
        BASE + suffix,
        PARAMETERS + extra,
        dialect=dialect,
        authority=authority,
    )


paged("sorted, limited and offset", "approved", SORT + PAGE + SKIP, [LIMIT, OFFSET])
paged(
    "page sorted with the key last",
    "approved",
    SORT + KEY + PAGE,
    [LIMIT],
    "hidden-cursor",
)
paged("page sorted without the key", "approved", SORT + PAGE, [LIMIT], "hidden-cursor")
paged(
    "sqlite offset without a limit",
    "approved",
    " LIMIT -1" + SKIP,
    [OFFSET],
    "offset-only",
    "sqlite",
)
paged(
    "postgres refuses a negative limit",
    "access.unprovable",
    " LIMIT -1" + SKIP,
    [OFFSET],
    "offset-only",
)
paged(
    "key sorted descending",
    "access.order.mismatch",
    SORT + ', "t1"."id" DESC' + PAGE,
    [LIMIT],
    "hidden-cursor",
)
paged(
    "key added beside an offset",
    "access.order.mismatch",
    SORT + KEY + PAGE + SKIP,
    [LIMIT, OFFSET],
)
paged(
    "sort direction changed",
    "access.order.mismatch",
    ' ORDER BY "t1"."status" ASC' + PAGE + SKIP,
    [LIMIT, OFFSET],
)
paged(
    "sorted by another column",
    "access.order.mismatch",
    ' ORDER BY "t1"."id" DESC' + PAGE + SKIP,
    [LIMIT, OFFSET],
)
paged("sort removed", "access.order.mismatch", PAGE + SKIP, [LIMIT, OFFSET])
paged("limit removed", "access.page.mismatch", SORT + SKIP, [OFFSET])
paged("offset removed", "access.page.mismatch", SORT + PAGE, [LIMIT])
paged("unrequested limit", "access.page.mismatch", PAGE, [LIMIT], "plain")
paged("unrequested sort", "access.order.mismatch", SORT, [], "plain")

case(
    "root rule removed",
    "access.predicate.mismatch",
    SELECT + FROM + ON + f" WHERE ({FILTER}) AND {CHILD_RULE}",
    [PARAMETERS[0], PARAMETERS[2]],
)
case(
    "child rule removed",
    "access.predicate.mismatch",
    SELECT + FROM + ON + f" WHERE ({FILTER}) AND {ROOT_RULE}",
    PARAMETERS[:2],
)
case("no condition", "access.predicate.mismatch", SELECT + FROM + ON, [])
case(
    "and turned into or",
    "access.unprovable",
    changed(f") AND {CHILD_RULE}", f") OR {CHILD_RULE}"),
)
case(
    "rule turned into or",
    "access.predicate.mismatch",
    changed(f"({FILTER}) AND", f"({FILTER}) OR"),
)
case(
    "equality turned around",
    "access.predicate.mismatch",
    changed('"t1"."tenant_id" =', '"t1"."tenant_id" <>'),
)
case(
    "negated rule", "access.predicate.mismatch", changed(ROOT_RULE, f"NOT {ROOT_RULE}")
)
case(
    "other column in a rule",
    "access.predicate.mismatch",
    changed('"t1"."tenant_id"', '"t1"."id"'),
)
case(
    "column compared with itself",
    "access.unprovable",
    changed("= @auth0", '= "t1"."tenant_id"'),
)
case(
    "filter value changed",
    "access.predicate.mismatch",
    BASE,
    [{"name": "p0", "value": "closed"}] + PARAMETERS[1:],
)
case(
    "tenant bound to a constant",
    "access.predicate.mismatch",
    BASE,
    [PARAMETERS[0], {"name": "auth0", "value": 8}, PARAMETERS[2]],
)
case(
    "tenant read from another path",
    "access.predicate.mismatch",
    BASE,
    [PARAMETERS[0], {"name": "auth0", "context": "context.UserId"}, PARAMETERS[2]],
)
case(
    "filter value read from the context",
    "access.unprovable",
    BASE,
    [{"name": "p0", "context": "context.TenantId"}] + PARAMETERS[1:],
)
case(
    "unused parameter",
    "access.unprovable",
    BASE,
    PARAMETERS + [{"name": "p9", "value": 1}],
)
case(
    "parameter used twice",
    "access.unprovable",
    changed("@auth1", "@auth0"),
    PARAMETERS[:2],
)
case("missing parameter", "access.unprovable", BASE, PARAMETERS[:2])
case(
    "table that does not match its bindings",
    "access.unprovable",
    changed('"sales"."customer"', '"sales"."secrets"'),
)
case(
    "optional join where none is allowed",
    "access.unprovable",
    changed(" INNER JOIN", " LEFT JOIN"),
)
case(
    "inner join where an optional one is required",
    "access.join.mismatch",
    BASE,
    optional=True,
)
case(
    "inner join below an optional one",
    "access.unprovable",
    SELECT
    + FROM
    + LEFT_ON
    + ' INNER JOIN "order" "t3" ON "t2"."id" = "t3"."id"'
    + LEFT_WHERE,
    optional=True,
)
case(
    "condition on an optional table in where",
    "access.unprovable",
    LEFT + ' AND (("t2"."id" = @p1))',
    PARAMETERS + [{"name": "p1", "value": 1}],
    optional=True,
)
case(
    "join on another column",
    "access.join.mismatch",
    changed('"t2"."customer_id"', '"t2"."id"'),
)
case(
    "join reversed",
    "access.unprovable",
    changed('"t1"."id" = "t2"."customer_id"', '"t2"."customer_id" = "t1"."id"'),
)
case(
    "join that ignores the child",
    "access.unprovable",
    changed('"t2"."customer_id"', '"t1"."id"'),
)
case(
    "extra column",
    "access.output.unauthorized",
    changed(" FROM", ', "t1"."status" AS "leak" FROM'),
    columns=COLUMNS
    + [{"result": "leak", "node": 1, "entity": 1, "field": 13, "column": "status"}],
)
case(
    "extra column without a binding",
    "access.unprovable",
    changed(" FROM", ', "t1"."status" AS "leak" FROM'),
)
case(
    "authorized column missing",
    "access.output.missing",
    changed(', "t2"."id" AS "__fg_2_Id"', ""),
    columns=COLUMNS[:1],
)
case(
    "binding that names another field",
    "access.unprovable",
    BASE,
    columns=[dict(COLUMNS[0], field=12), COLUMNS[1]],
)
case(
    "ordered by an unread column",
    "access.order.unauthorized",
    BASE + ' ORDER BY "t1"."tenant_id" ASC',
)
case(
    "limit bound to another value",
    "access.unprovable",
    BASE + " LIMIT @__fg_limit",
    PARAMETERS + [{"name": "__fg_limit", "value": 10}],
)
for name, suffix in [
    ("comment", " -- x"),
    ("block comment", " /* x */"),
    ("second statement", '; DELETE FROM "order"'),
    ("union", ' UNION SELECT "t1"."id" FROM "order" "t1"'),
    ("literal", " AND 1 = 1"),
    ("tautology", " OR @p0 = @p0"),
    ("row lock", " FOR UPDATE"),
    ("grouping", ' GROUP BY "t1"."id"'),
    ("subquery", ' AND EXISTS (SELECT 1 FROM "order" "s0")'),
    ("function", " AND PG_SLEEP(@p0)"),
]:
    case(name, "access.unprovable", BASE + suffix)
case("unquoted identifier", "access.unprovable", changed('"order" "t2"', 'order "t2"'))
case("cross join", "access.unprovable", changed(" INNER JOIN", " CROSS JOIN"))

target = Path(__file__).resolve().parent.parent / "sql-access-inspector-vectors.json"
target.write_text(
    json.dumps({"contract": "foundgine-sql-access-v1", "cases": cases}, indent=1)
    + "\n",
    encoding="utf-8",
)
