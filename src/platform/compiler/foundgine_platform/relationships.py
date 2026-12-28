"""Relationship and correlation generation (compiler pass relationship-and-correlation-generation).

Turns the relationships declared on Model contracts into a resolved graph (nodes, edges, inverses) and derives
correlation keys: sets of properties, across models, that denote the same business key because relationships join them.
Diagnostics: RELATIONSHIP_DUPLICATE, RELATIONSHIP_NAME_COLLISION, RELATIONSHIP_TARGET_UNKNOWN,
RELATIONSHIP_JOIN_MISSING, RELATIONSHIP_PROPERTY_UNKNOWN, RELATIONSHIP_KEY_TYPE_MISMATCH (errors),
RELATIONSHIP_TARGET_NOT_UNIQUE (warning).
"""

from __future__ import annotations

from .contracts import Contract
from .diagnostics import Diagnostics
from .registry import Registries


def model_id(contract: Contract) -> str:
    spec = contract.spec
    return f"{spec['domain']}.{spec['name']}@{spec['version']}"


def unique_models(r: Registries) -> list[Contract]:
    return sorted({id(c): c for c in r.models.values()}.values(), key=model_id)


def resolve_model(ref: str, domain: str, r: Registries) -> Contract | None:
    """An unqualified Name@version resolves inside the referring model's domain first."""
    return r.models.get(f"{domain}.{ref}") or r.models.get(ref)


def readable_property(prop: dict) -> bool:
    return prop.get("semantic") is not False and (
        prop.get("classification") not in ("sensitive", "personal")
        or prop.get("semantic") is True
    )


def _is_unique(model: Contract, name: str) -> bool:
    spec = model.spec
    identity = spec.get("identity") or [
        p["name"] for p in spec["properties"] if p.get("classification") == "identifier"
    ]
    return name in identity


def build_graph(r: Registries, d: Diagnostics) -> dict:
    nodes, edges = {}, []
    for model in unique_models(r):
        spec, mid = model.spec, model_id(model)
        nodes[mid] = {
            "domain": spec["domain"],
            "name": spec["name"],
            "version": spec["version"],
            "source": model.source,
        }
        props = {p["name"]: p for p in spec["properties"]}
        seen = set()
        for rel in spec.get("relationships", []):
            where = f"{mid}.{rel['name']}"
            if rel["name"] in seen:
                d.error(
                    "RELATIONSHIP_DUPLICATE",
                    where,
                    f"Model {mid!r} declares relationship {rel['name']!r} twice.",
                )
                continue
            seen.add(rel["name"])
            if rel["name"] in props:
                d.error(
                    "RELATIONSHIP_NAME_COLLISION",
                    where,
                    f"Relationship {rel['name']!r} has the name of a property.",
                )
                continue
            target = resolve_model(rel["target"], spec["domain"], r)
            if target is None:
                domains = r.ambiguous_models.get(rel["target"])
                d.error(
                    "RELATIONSHIP_TARGET_UNKNOWN",
                    where,
                    f"Target model {rel['target']!r} is not registered."
                    if not domains
                    else f"Target {rel['target']!r} is declared by several domains {domains}; qualify it.",
                )
                continue
            source_property, target_property = (
                rel.get("sourceProperty"),
                rel.get("targetProperty"),
            )
            if not source_property or not target_property:
                d.error(
                    "RELATIONSHIP_JOIN_MISSING",
                    where,
                    "A relationship must declare sourceProperty and targetProperty.",
                )
                continue
            target_props = {p["name"]: p for p in target.spec["properties"]}
            missing = [
                (model_id(m), n)
                for m, n, table in (
                    (model, source_property, props),
                    (target, target_property, target_props),
                )
                if n not in table
            ]
            for owner, name in missing:
                d.error(
                    "RELATIONSHIP_PROPERTY_UNKNOWN",
                    where,
                    f"Join property {name!r} is not declared on {owner!r}.",
                )
            if missing:
                continue
            if props[source_property]["type"] != target_props[target_property]["type"]:
                d.error(
                    "RELATIONSHIP_KEY_TYPE_MISMATCH",
                    where,
                    f"Join types differ: {source_property} is {props[source_property]['type']}, "
                    f"{target_property} is {target_props[target_property]['type']}.",
                )
                continue
            if rel["cardinality"] == "one" and not _is_unique(target, target_property):
                d.warning(
                    "RELATIONSHIP_TARGET_NOT_UNIQUE",
                    where,
                    f"Cardinality one, but {target_property!r} is not part of {model_id(target)!r} identity.",
                )
            edges.append(
                {
                    "from": mid,
                    "name": rel["name"],
                    "to": model_id(target),
                    "cardinality": rel["cardinality"],
                    "sourceProperty": source_property,
                    "targetProperty": target_property,
                    "type": props[source_property]["type"],
                }
            )
    edges.sort(key=lambda e: (e["from"], e["name"]))
    for edge in edges:
        inverse = [
            o["name"]
            for o in edges
            if (o["from"], o["to"], o["sourceProperty"], o["targetProperty"])
            == (
                edge["to"],
                edge["from"],
                edge["targetProperty"],
                edge["sourceProperty"],
            )
        ]
        edge["inverse"] = inverse[0] if inverse else None
    return {"nodes": nodes, "edges": edges}


def correlation_keys(graph: dict) -> dict:
    parent: dict = {}

    def find(x):
        parent.setdefault(x, x)
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    for e in graph["edges"]:
        a, b = (
            find((e["from"], e["sourceProperty"])),
            find((e["to"], e["targetProperty"])),
        )
        if a != b:
            parent[max(a, b)] = min(a, b)
    groups: dict = {}
    for member in sorted(parent):
        groups.setdefault(find(member), []).append(member)
    types = {(e["from"], e["sourceProperty"]): e["type"] for e in graph["edges"]}
    out = []
    for members in groups.values():
        member_set = set(members)
        out.append(
            {
                "id": f"{members[0][0]}.{members[0][1]}",
                "type": next(types[m] for m in members if m in types),
                "members": [{"model": m, "property": p} for m, p in members],
                "relationships": sorted(
                    f"{e['from']}.{e['name']}"
                    for e in graph["edges"]
                    if (e["from"], e["sourceProperty"]) in member_set
                ),
            }
        )
    return {"groups": sorted(out, key=lambda g: g["id"])}
