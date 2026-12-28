#!/usr/bin/env python3
"""Verify Shop's fluent C# and Java authorization declarations against the canonical IR fixture.

This is a source-contract check, not a substitute for running either source generator.
"""

from pathlib import Path
import json

ROOT = Path(__file__).resolve().parents[2]
fixture = json.loads(
    (ROOT / "docs/architecture/aot/shop-authorization-ir-v1.json").read_text(
        encoding="utf-8"
    )
)
cs = (
    ROOT
    / "src/csharp/samples/Foundgine.Comparison/Foundgine.Shop/Domain/ShopAuthorizationModel.cs"
).read_text(encoding="utf-8")
java = (
    ROOT
    / "src/java/samples/foundgine-comparison/foundgine-shop/src/main/java/com/foundgine/samples/comparison/shop/ShopAuthorizationModel.java"
).read_text(encoding="utf-8")

if fixture.get("schemaVersion") != 1 or fixture.get("actorType") != "ShopActor":
    raise SystemExit("Unsupported Shop authorization IR fixture")
if [x["semanticId"] for x in fixture["entities"]] != [
    "Customer",
    "Order",
    "OrderLine",
    "Product",
]:
    raise SystemExit("Shop authorization entity fixture changed unexpectedly")

checks = {
    "C#": (
        cs,
        [
            "Authorization<ShopActor>",
            'Claim(x => x.CustomerId, "customer_id")',
            '.Role("customer")',
            ".Read<Customer>((actor, customer) => actor.CustomerId == customer.Id)",
            ".Read<Order>((actor, order) => actor.CustomerId == order.CustomerId)",
            ".ReadNested<OrderLine>()",
            ".Read<Product>()",
            '.Role("manager")',
        ],
    ),
    "Java": (
        java,
        [
            "authorization(ShopActor.class)",
            'claim(ShopActor::customerId, "customer_id")',
            '.role("customer")',
            "readWhere(Customer.class, ShopActor::customerId, Customer::id)",
            "readWhere(Order.class, ShopActor::customerId, Order::customerId)",
            "readNested(OrderLine.class)",
            "read(Product.class)",
            '.role("manager")',
        ],
    ),
}
for language, (source, required) in checks.items():
    missing = [token for token in required if token not in source]
    if missing:
        raise SystemExit(
            f"{language} Shop fluent authorization declaration is missing: {missing}"
        )
    if "FoundgineAuthorizationDeclaration" in source:
        raise SystemExit(
            f"{language} Shop must use fluent declarations, not a manually maintained IR annotation"
        )

if len(fixture["roles"]) != 2 or [r["name"] for r in fixture["roles"]] != [
    "customer",
    "manager",
]:
    raise SystemExit("Shop authorization role fixture changed unexpectedly")
customer = fixture["roles"][0]["grants"]
if [(g["entityId"], g["scope"]) for g in customer] != [
    ("Customer", "root"),
    ("Order", "root"),
    ("OrderLine", "nested"),
    ("Product", "root"),
]:
    raise SystemExit("Shop customer role grants do not match the canonical fixture")
if (
    customer[0]["predicate"]["right"]["name"] != "Id"
    or customer[1]["predicate"]["right"]["name"] != "CustomerId"
):
    raise SystemExit("Shop row predicates do not match the canonical fixture")
print("Shop authorization fluent-source contract: PASS (C#, Java, canonical fixture)")
