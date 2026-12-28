#!/usr/bin/env python3
"""Randomised parity test: the same random requests go to Foundgine.Shop and HotChocolate.Shop over GraphQL, REST and MCP,
and the data must match. Callers, filters, ids and page windows are drawn from --seed (default 1), so every run is
reproducible but different seeds exercise different relationship shapes (customers with 0, 1 or many orders, ...).

usage: parity.py <foundgine-url> <hotchocolate-url> [--seed N] [--cases N]
Needs the seed from db/seed.sql (>= 1000 rows per entity); stdlib only."""

import argparse, json, random, subprocess, sys, urllib.request, urllib.error

ap = argparse.ArgumentParser()
ap.add_argument("foundgine")
ap.add_argument("hotchocolate")
ap.add_argument("--seed", type=int, default=1)
ap.add_argument("--cases", type=int, default=60)
a = ap.parse_args()
F, H = a.foundgine.rstrip("/"), a.hotchocolate.rstrip("/")
rnd = random.Random(a.seed)
MINT = __file__.replace("parity.py", "mint_token.py")


def tok(*x):
    return subprocess.check_output([sys.executable, MINT, *x], text=True).strip()


def http(url, body, token, method="POST", extra=None):
    h = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        **(extra or {}),
    }
    if token:
        h["Authorization"] = "Bearer " + token
    req = urllib.request.Request(
        url, json.dumps(body).encode() if body is not None else None, h, method=method
    )
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def js(text):
    try:
        return json.loads(text)
    except Exception:
        pass
    for l in text.splitlines():  # MCP replies may be framed as SSE
        if l.startswith("data:"):
            try:
                return json.loads(l[5:].strip())
            except Exception:
                pass
    return None


def norm(x):
    if isinstance(x, list):
        return sorted((norm(i) for i in x), key=lambda i: json.dumps(i, sort_keys=True))
    if isinstance(x, dict):
        return {k.lower(): norm(v) for k, v in sorted(x.items())}
    if isinstance(x, (int, float)) and not isinstance(x, bool):
        return round(float(x), 2)
    return x


# ---- transports: each returns (http status, rows or None). rows are flat dicts for REST/MCP, GraphQL data for graphql ----
def graphql(base, q, t):
    c, b = http(base + "/graphql", {"query": q}, t)
    d = js(b) or {}
    return c, (d.get("data") if not d.get("errors") else None)


def rest(base, path, t):
    c, b = http(base + "/api/" + path, None, t, "GET")
    return c, js(b) if c == 200 else None


def mcp(base, is_foundgine, root, fields, flt, limit, offset, t):
    if is_foundgine:
        intent = {"rootEntity": root, "selections": [{"field": f} for f in fields]}
        if flt:
            intent["filter"] = (
                flt[0] if len(flt) == 1 else {"kind": "and", "expressions": flt}
            )
        if limit:
            intent["limit"] = limit
        if offset:
            intent["offset"] = offset
        name, args = "foundgine_query_semantic", {"intentJson": json.dumps(intent)}
    else:
        name = {
            "Customer": "query_customers",
            "Product": "query_products",
            "Order": "query_orders",
            "OrderLine": "query_order_lines",
        }[root]
        args = {}
        for f in flt:
            args[
                {
                    "Id": "id",
                    "CustomerId": "customerId",
                    "Status": "status",
                    "OrderId": "orderId",
                }[f["field"]]
            ] = f["value"]
        if limit:
            args["limit"] = limit
        if offset:
            args["offset"] = offset
    c, b = http(
        base + "/mcp",
        {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {"name": name, "arguments": args},
        },
        t,
    )
    msg = js(b) or {}
    res = msg.get("result") or {}
    if c != 200 or res.get("isError") or "error" in msg:
        return c, None
    text = "".join(x.get("text", "") for x in res.get("content") or [])
    try:
        data = json.loads(text)
    except Exception:
        return c, None
    return c, (data.get("rows") if isinstance(data, dict) else data)


def eq(field, v):
    return {"kind": "field", "field": field, "operator": "Eq", "value": v}


ORDER = ["Id", "CustomerId", "Status", "Total"]
CUST = ["Id", "FirstName", "LastName", "Email"]
PROD = ["Id", "Sku", "Name", "Price"]
LINE = ["Id", "OrderId", "ProductId", "Quantity", "UnitPrice"]

NCUST, NPROD = (
    2000,
    1500,
)  # the default seed; override with the env of a different seed if you regenerate
mgr = tok("manager")
statuses = ["PENDING", "SHIPPED", "DELIVERED"]
fail = total = 0


def check(name, ok, detail=""):
    global fail, total
    total += 1
    fail += not ok
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else "\n   " + detail[:400]))


def same(name, f, h, expect=200):
    ok = (
        f[0] == expect
        and h[0] == expect
        and f[1] is not None
        and h[1] is not None
        and norm(f[1]) == norm(h[1])
    )
    check(
        name,
        ok,
        f"foundgine={f[0]} {json.dumps(f[1])[:150]}\n   hotchocolate={h[0]} {json.dumps(h[1])[:150]}",
    )


def denied(name, f, h):
    ok = lambda r: r[0] in (401, 403) or r[1] is None
    check(name, ok(f) and ok(h), f"foundgine={f[0]} hotchocolate={h[0]}")


for i in range(a.cases):
    cid = rnd.randint(1, NCUST)
    status = rnd.choice(statuses)
    limit = rnd.choice([None, 5, 25, 100])
    off = rnd.choice([None, 0, 3])
    who = rnd.choice(["manager", "customer"])
    t = mgr if who == "manager" else tok("customer", str(cid))
    kind = rnd.choice(
        ["orders", "orders-filter", "customer-tree", "products", "customers", "lines"]
    )
    tag = f"[{i:02d}] {who}{'' if who == 'manager' else ' ' + str(cid)} {kind}"
    if kind in ("orders", "orders-filter"):
        flt = [eq("CustomerId", cid)] if kind == "orders-filter" else []
        flt += [eq("Status", status)] if rnd.random() < 0.5 else []
        q = ("customerId=%d&" % cid if kind == "orders-filter" else "") + (
            ("status=%s&" % status) if flt and flt[-1]["field"] == "Status" else ""
        )
        if limit:
            q += f"limit={limit}&"
        if off:
            q += f"offset={off}&"
        if (
            limit or off
        ):  # a page window is only comparable when both arms order the same way: skip rows compare, check size only
            f, h = rest(F, "orders?" + q, t), rest(H, "orders?" + q, t)
            check(
                tag + " REST page size",
                f[0] == h[0] == 200 and len(f[1]) == len(h[1]),
                f"{f[0]}/{h[0]} {len(f[1] or [])}/{len(h[1] or [])}",
            )
        else:
            same(tag + " REST", rest(F, "orders?" + q, t), rest(H, "orders?" + q, t))
            same(
                tag + " MCP",
                mcp(F, True, "Order", ORDER, flt, None, None, t),
                mcp(H, False, "Order", ORDER, flt, None, None, t),
            )
        gq = "{ order%s { id status total customer { id } } }" % (
            ("(where:{customerId:{eq:%d}})" % cid) if kind == "orders-filter" else ""
        )
        same(tag + " GraphQL", graphql(F, gq, t), graphql(H, gq, t))
    elif kind == "customer-tree":
        gq = (
            "{ customer(where:{id:{eq:%d}}) { id lastName orders { id status lines { quantity unitPrice product { sku name price } } } } }"
            % cid
        )
        same(tag + " GraphQL nested", graphql(F, gq, t), graphql(H, gq, t))
        same(
            tag + " REST customer",
            rest(F, f"customers?id={cid}", t),
            rest(H, f"customers?id={cid}", t),
        )
        same(
            tag + " MCP customer",
            mcp(F, True, "Customer", CUST, [eq("Id", cid)], None, None, t),
            mcp(H, False, "Customer", CUST, [eq("Id", cid)], None, None, t),
        )
    elif kind == "products":
        lim = rnd.choice([10, 50, 200])
        f, h = rest(F, f"products?limit={lim}", t), rest(H, f"products?limit={lim}", t)
        check(
            tag + " REST limit",
            f[0] == h[0] == 200 and len(f[1]) == len(h[1]) == lim,
            f"{f[0]}/{h[0]}",
        )
        pq = "{ product(where:{id:{eq:%d}}) { id sku name price } }" % rnd.randint(
            1, NPROD
        )  # eq only: the operator both arms share
        same(tag + " GraphQL", graphql(F, pq, t), graphql(H, pq, t))
    elif kind == "customers":
        f, h = rest(F, "customers", t), rest(H, "customers", t)
        check(
            tag + " REST rows",
            f[0] == h[0] == 200
            and len(f[1]) == len(h[1]) == (NCUST if who == "manager" else 1),
            f"{f[0]}/{h[0]} {len(f[1] or [])}/{len(h[1] or [])}",
        )
    else:
        oid = rnd.randint(1, 3000)
        if who == "manager":
            same(
                tag + " REST",
                rest(F, f"order-lines?orderId={oid}", t),
                rest(H, f"order-lines?orderId={oid}", t),
            )
            same(
                tag + " MCP",
                mcp(F, True, "OrderLine", LINE, [eq("OrderId", oid)], None, None, t),
                mcp(H, False, "OrderLine", LINE, [eq("OrderId", oid)], None, None, t),
            )
        else:
            denied(
                tag + " REST denied",
                rest(F, f"order-lines?orderId={oid}", t),
                rest(H, f"order-lines?orderId={oid}", t),
            )
            denied(
                tag + " GraphQL root denied",
                graphql(F, "{ orderLine { id } }", t),
                graphql(H, "{ orderLine { id } }", t),
            )
            denied(
                tag + " MCP denied",
                mcp(F, True, "OrderLine", LINE, [], None, None, t),
                mcp(H, False, "OrderLine", LINE, [], None, None, t),
            )

# fixed negative controls, identical to samples/Foundgine.Comparison/tools/parity.py
for name, t in [
    ("no token", None),
    ("bad signature", tok("manager", "--bad-sig")),
    ("expired", tok("manager", "--expired")),
    ("missing tenant", tok("manager", "--no-tenant")),
]:
    denied(
        name + " GraphQL",
        graphql(F, "{ product { id } }", t),
        graphql(H, "{ product { id } }", t),
    )
    denied(name + " REST", rest(F, "products", t), rest(H, "products", t))
    denied(
        name + " MCP",
        mcp(F, True, "Product", PROD, [], None, None, t),
        mcp(H, False, "Product", PROD, [], None, None, t),
    )
print(f"\n{total - fail}/{total} passed (seed {a.seed})")
sys.exit(1 if fail else 0)
