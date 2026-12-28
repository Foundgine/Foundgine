#!/usr/bin/env python3
"""Checks a generated workspace's YAML without .NET or Java (adapted from tools/check-advanced-yaml-sample.py).
Usage: check_workspace_yaml.py <repo-root> <workspace>. Needs: pip install pyyaml jsonschema"""

import collections, json, pathlib, sys
import jsonschema, yaml

repo, ws = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
defs = ws / "definitions"
root = yaml.safe_load((defs / "foundgine.root.yaml").read_text())
doc = {k: v for k, v in root.items() if k != "include"}
doc["models"], doc["integrations"], assets = [], [], []
for inc in root["include"]:
    part = yaml.safe_load((defs / inc).read_text())
    doc["models"] += part.get("models", [])
    doc["integrations"] += part.get("integrations", [])
    assets += part.get("assets", [])
    if "authorization" in part:
        doc["authorization"] = part["authorization"]
schema = json.loads(
    (repo / "src/conformance/configuration/schema/foundgine.schema.json").read_text()
)
problems = [
    f"schema: {e.message[:160]}"
    for e in jsonschema.Draft202012Validator(schema).iter_errors(doc)
]
asset_ids = {a["id"] for a in assets}
integ = {i["model"]: i for i in doc["integrations"]}
by_name = collections.defaultdict(list)
for m in doc["models"]:
    by_name[m["name"]].append(m)
for m in doc["models"]:
    n, props = m["name"], {p["name"]: p["type"] for p in m["properties"]}
    b = integ.get(f"{n}@{m['version']}")
    if not b or b["kind"] != "db":
        problems.append(f"{n}: no db integration")
        continue
    db = b["db"]
    if db["connectionRef"] not in asset_ids:
        problems.append(f"{n}: unknown asset")
    if sum(p.get("classification") == "identifier" for p in m["properties"]) != 1:
        problems.append(f"{n}: needs exactly one identifier")
    if set(db["propertyMappings"]) != set(props):
        problems.append(f"{n}: propertyMappings do not cover properties")
    for x in m["semantic"].get("dimensions", []) + m["semantic"].get("measures", []):
        if x not in props:
            problems.append(f"{n}: dimension/measure {x} is not a property")
    for r in m["semantic"]["relationships"]:
        if r["target"] not in by_name:
            problems.append(f"{n}.{r['name']}: unknown target")
            continue
        s = props.get(r["sourceProperty"])
        t = {
            p["type"]
            for tm in by_name[r["target"]]
            for p in tm["properties"]
            if p["name"] == r["targetProperty"]
        }
        if s not in {"string", "int32", "int64", "uuid"} or t != {s}:
            problems.append(f"{n}.{r['name']}: join {s} -> {t}")
known = {m["name"].lower() for m in doc["models"]}
for role, rules in ((doc.get("authorization") or {}).get("roles") or {}).items():
    for section in ("read", "create", "update", "delete"):
        for entity in rules.get(section, []):
            if entity.lower() not in known:
                problems.append(f"role {role}: {section} names unknown entity {entity}")
print(
    "\n".join(problems)
    or f"OK: {len(doc['models'])} models, {len(doc['integrations'])} integrations"
)
sys.exit(1 if problems else 0)
