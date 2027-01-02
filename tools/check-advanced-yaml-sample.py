#!/usr/bin/env python3
"""Checks the shared Advanced Supply Chain YAML contract without .NET or Java.

Validates the merged YAML against the JSON Schema (models are contracts, integrations bind them), re-checks the semantic rules the runtime compilers enforce
(relationship targets, join property types, identity, mappings, alias clashes) and confirms schema.sql
declares exactly the tables and columns the YAML maps. It is a drift detector, not a substitute for the compilers'
own tests. Requires: pip install pyyaml jsonschema
"""

import collections, json, pathlib, re, sys
import jsonschema, yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
SAMPLE = ROOT / "codegen/input/supply-chain/definitions"
SCHEMA = ROOT / "src/conformance/configuration/schema/foundgine.schema.json"
JOIN_TYPES = {"string", "int32", "int64", "uuid"}

root = yaml.safe_load((SAMPLE / "advanced.yaml").read_text())
doc = {k: v for k, v in root.items() if k != "include"}
doc["models"], doc["integrations"], assets = [], [], []
for inc in root["include"]:
    part = yaml.safe_load((SAMPLE / inc).read_text())
    doc["models"] += part.get("models", [])
    doc["integrations"] += part.get("integrations", [])
    assets += part.get("assets", [])

problems = [
    f"schema: {e.message[:160]}"
    for e in jsonschema.Draft202012Validator(
        json.loads(SCHEMA.read_text())
    ).iter_errors(doc)
]
asset_ids = {a["id"] for a in assets}
integrations = {i["model"]: i for i in doc["integrations"]}
by_name = collections.defaultdict(list)
for m in doc["models"]:
    by_name[m["name"]].append(m)

for m in doc["models"]:
    n, props = m["name"], {p["name"]: p["type"] for p in m["properties"]}
    if {"classification", "integration", "hooks"} & set(m):
        problems.append(
            f"{n}: model carries provider fields; those belong in an integration"
        )
    bound = integrations.get(f"{n}@{m['version']}")
    if bound is None or bound["kind"] != "db":
        problems.append(f"{n}: no db integration")
        continue
    db = bound["db"]
    if db["connectionRef"] not in asset_ids:
        problems.append(f"{n}: unknown asset")
    if sum(p.get("classification") == "identifier" for p in m["properties"]) != 1:
        problems.append(f"{n}: needs exactly one identifier")
    if set(db["propertyMappings"]) != set(props):
        problems.append(f"{n}: propertyMappings do not cover properties")
    for k in db["key"]:
        if k not in db["propertyMappings"].values():
            problems.append(f"{n}: key {k} is not a mapped column")
    sem = m["semantic"]
    for x in sem.get("dimensions", []) + sem.get("measures", []):
        if x not in props:
            problems.append(f"{n}: dimension/measure {x} is not a property")
    if {a.lower() for a in sem.get("aliases", [])} & {
        a.lower() for a in sem.get("aliasWeights", {})
    }:
        problems.append(f"{n}: alias in both aliases and aliasWeights")
    for r in sem["relationships"]:
        if r["target"] not in by_name:
            problems.append(f"{n}.{r['name']}: unknown target")
            continue
        src = props.get(r["sourceProperty"])
        tgt = {
            p["type"]
            for t in by_name[r["target"]]
            for p in t["properties"]
            if p["name"] == r["targetProperty"]
        }
        if src not in JOIN_TYPES or tgt != {src}:
            problems.append(f"{n}.{r['name']}: join {src} -> {tgt}")

# schema.sql must declare exactly the mapped tables and columns (v1 and v2 Product share a table).
ddl = {
    m.group(1): set(re.findall(r"^\s{2}(\w+) ", m.group(2), re.M)) - {"PRIMARY"}
    for m in re.finditer(
        r"CREATE TABLE IF NOT EXISTS (\w+) \((.*?)\n\);",
        (ROOT / "codegen/input/supply-chain/reference/schema.sql").read_text(),
        re.S,
    )
}
yaml_tables = {
    i["db"]["table"]: set(i["db"]["propertyMappings"].values())
    for i in doc["integrations"]
    if i["kind"] == "db"
}
if ddl != yaml_tables:
    problems.append(
        f"schema.sql differs from YAML mappings: {sorted(set(ddl) ^ set(yaml_tables)) or 'columns differ'}"
    )

print(
    f"{len(doc['models'])} model documents, {len(by_name)} logical models, {len(yaml_tables)} tables"
)
print("OK" if not problems else "\n".join(problems))
sys.exit(1 if problems else 0)
