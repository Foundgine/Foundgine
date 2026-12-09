#!/usr/bin/env python3
"""Generate the CRM and ERP semantic vocabularies from their YAML domain contracts.

  python3 scripts/semantic-vocabulary.py            check generated files and composition references
  python3 scripts/semantic-vocabulary.py --write    regenerate the published vocabulary JSON files

Canonical domain YAML is compiled by scripts/compile-enterprise-yaml.py. The compatibility files consumed here are generated artifacts. The host declarations still supply some physical mapped properties and authorization boundaries pending migration:
  CRM: CrmModel.cs + CrmAuthorizationConfiguration.cs
  ERP: ErpFoundgineModel.java (JPA persistence metadata + orchestrator role field exclusions)

The orchestration-owned composition.v1.json declares references only; it does not define entities, fields or values.
The generator validates every reference against the YAML-derived vocabularies. Requires PyYAML; Foundgine is not executed.
"""
import json
import pathlib
import re
import sys

import yaml

# The generated YAML is a root file plus includes; use the contract reference loader (same merge as the runtime).
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[3] / "tools" / "yaml-pipeline"))
from yaml_contract import load_with_includes  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
ERP_MODEL = ROOT / "erp/src/main/java/com/enterprise/erp/foundgine/ErpFoundgineModel.java"
CRM_MODEL = ROOT / "crm/src/Crm.Api/Domain/CrmModel.cs"
CRM_AUTH = ROOT / "crm/src/Crm.Api/Domain/CrmAuthorizationConfiguration.cs"
CRM_YAML = ROOT / "crm/src/Crm.Api/Configuration/crm.yaml"  # generated from crm/definition
ERP_YAML = ROOT / "erp/src/main/resources/foundgine/erp.yaml"  # generated from erp/definition
OUT = ROOT / "contracts/semantic"
COMPOSITION = OUT / "composition.v1.json"
SCHEMA = "foundgine.semantic-vocabulary.v1"
MAX_LIST_VALUES = 50
MAX_FRAGMENTS = 8


def fail(msg):
    raise SystemExit(f"semantic-vocabulary: {msg}")


def need(found, what):
    if not found:
        fail(f"found no {what}; the declaration style changed, update this script")
    return found


def read(path):
    return path.read_text(encoding="utf-8").replace("\r\n", "\n")


def load_yaml(path, domain):
    try:
        doc = load_with_includes(path)
    except (yaml.YAMLError, ValueError, OSError) as exc:
        fail(f"cannot parse {path.relative_to(ROOT)}: {exc}")
    if not isinstance(doc, dict) or doc.get("schemaVersion") != 1:
        fail(f"{path.relative_to(ROOT)} must be a schemaVersion: 1 mapping")
    if str(doc.get("domain", {}).get("name", "")).lower() != domain:
        fail(f"{path.relative_to(ROOT)} declares the wrong domain")
    models = doc.get("models")
    if not isinstance(models, list) or not models:
        fail(f"{path.relative_to(ROOT)} has no models")
    names = [m.get("name") for m in models]
    if any(not n for n in names) or len(names) != len(set(names)):
        fail(f"{path.relative_to(ROOT)} has missing or duplicate model names")
    return doc


def strip_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r'(?m)(?<![:\"])//.*$', "", text)


def call_blocks(text, opener):
    for m in re.finditer(opener, text):
        depth, i, in_str = 1, m.end(), False
        while i < len(text) and depth:
            c = text[i]
            if c == '"' and text[i - 1] != "\\":
                in_str = not in_str
            elif not in_str:
                depth += c == "("
                depth -= c == ")"
            i += 1
        if depth:
            fail(f"unbalanced parentheses after {m.group(0)!r}")
        yield m, text[m.end():i - 1]


def pascal(getter):
    return getter[3:] if getter.startswith("get") else getter


def entity(name, aliases, key, fields, internal, relationships, readable=True, values=None):
    return {
        "name": name, "readable": readable, "key": key,
        "aliases": sorted(({"alias": a, "weight": w} for a, w in aliases), key=lambda x: x["alias"]),
        "fields": sorted(fields), "internalFields": sorted(internal),
        "relationships": sorted(relationships, key=lambda r: r["name"]),
        "values": {k: v for k, v in sorted((values or {}).items())},
    }


def yaml_semantics(model):
    sem = model.get("semantic") or {}
    aliases = sem.get("aliasWeights") or {}
    if not isinstance(aliases, dict):
        fail(f"YAML model {model['name']} aliasWeights must be a mapping")
    relationships = []
    seen = set()
    for rel in sem.get("relationships") or []:
        cardinality = str(rel.get("cardinality", "")).upper()
        if cardinality not in ("ONE", "MANY"):
            fail(f"YAML relationship {model['name']}.{rel.get('name')} has invalid cardinality")
        if not rel.get("name") or rel["name"] in seen:
            fail(f"YAML model {model['name']} has a missing or duplicate relationship name")
        if not rel.get("target") or not rel.get("sourceProperty") or not rel.get("targetProperty"):
            fail(f"YAML relationship {model['name']}.{rel['name']} must declare target and both join properties")
        seen.add(rel["name"])
        relationships.append({
            "name": rel["name"], "target": rel["target"], "cardinality": cardinality,
        })
    return [(str(a), int(w)) for a, w in aliases.items()], relationships


def validate_yaml_joins(doc):
    models = {m["name"]: m for m in doc["models"]}
    for model in doc["models"]:
        for rel in (model.get("semantic") or {}).get("relationships") or []:
            target = models.get(rel.get("target"))
            if target is None:
                fail(f"YAML relationship {model['name']}.{rel.get('name')} targets unknown model {rel.get('target')}")
            source_properties = {p.get("name") for p in model.get("properties", [])}
            target_properties = {p.get("name") for p in target.get("properties", [])}
            if rel.get("sourceProperty") not in source_properties:
                fail(f"YAML relationship {model['name']}.{rel.get('name')} source property {rel.get('sourceProperty')} is undeclared")
            if rel.get("targetProperty") not in target_properties:
                fail(f"YAML relationship {model['name']}.{rel.get('name')} target property {rel.get('targetProperty')} is undeclared")


def crm_vocabulary():
    doc = load_yaml(CRM_YAML, "crm")
    validate_yaml_joins(doc)
    model_text = strip_comments(read(CRM_MODEL))
    auth = strip_comments(read(CRM_AUTH))
    mapped, keys = {}, {}
    for m, body in call_blocks(model_text, r"model\.Persistence<(\w+)>\("):
        typ = m.group(1)
        declared = re.search(r"HasKey\(x\s*=>\s*x\.(\w+)\)", body)
        keys[typ] = declared.group(1) if declared else "Id"
        mapped[typ] = need(re.findall(r"p\.Property\(x\s*=>\s*x\.(\w+)\)", body), f"mapped CRM properties for {typ}")

    if len(re.findall(r"\.Role\(", auth)) != 1 or "CrmRoles.Orchestrator" not in auth:
        fail("CrmAuthorizationConfiguration must declare exactly one role, CrmRoles.Orchestrator")
    granted = set(re.findall(r"\.Read<(\w+)>\(", auth))
    excluded = {}
    for typ, args in re.findall(r"\.Fields<(\w+)>\(f\s*=>\s*f\.Exclude\((.*?)\)\)\s*(?=[;\n.])", auth, re.S):
        excluded.setdefault(typ, set()).update(re.findall(r"x\s*=>\s*x\.(\w+)", args))
    for typ in granted | set(excluded):
        if typ not in mapped:
            fail(f"CRM authorization names {typ}, which has no Persistence<{typ}> mapping")
    for typ, hidden in excluded.items():
        if typ not in granted or not hidden.issubset(set(mapped[typ])):
            fail(f"CRM authorization exclusions for {typ} do not match its granted mapped fields")

    out = []
    known = {m["name"] for m in doc["models"]}
    for model in doc["models"]:
        name = model["name"]
        aliases, relationships = yaml_semantics(model)
        for rel in relationships:
            if rel["target"] not in known:
                fail(f"CRM YAML relationship {name}.{rel['name']} targets unknown model {rel['target']}")
        typ = name
        # The mapping table's CLR name is identical to its YAML model name.
        if typ not in mapped:
            fail(f"CRM YAML model {name} has no Persistence<{typ}> mapping")
        internal = excluded.get(typ, set()) if typ in granted else set()
        fields = [f for f in mapped[typ] if f not in internal] if typ in granted else []
        key = keys.get(typ, "Id")
        if key not in mapped[typ]:
            fail(f"CRM key {typ}.{key} is not mapped")
        out.append(entity(name, aliases, key, fields, internal, relationships, readable=typ in granted))
    return {
        "schema": SCHEMA, "domain": "crm", "tenantField": "TenantId",
        "generatedFrom": [CRM_YAML.relative_to(ROOT).as_posix(), CRM_MODEL.relative_to(ROOT).as_posix(),
                          CRM_AUTH.relative_to(ROOT).as_posix()],
        "entities": sorted(out, key=lambda x: x["name"]),
    }


def erp_vocabulary():
    doc = load_yaml(ERP_YAML, "erp")
    validate_yaml_joins(doc)
    text = strip_comments(read(ERP_MODEL))
    # These names are host implementation types, not semantic declarations. YAML remains authoritative for
    # entity names, aliases and relationships; this small adapter connects YAML models to JPA classes.
    types = {"Customer": "ErpCustomer", "SalesOrder": "SalesOrder", "Return": "ErpReturn",
             "Shipment": "ErpShipment", "Invoice": "ErpInvoice", "Payment": "ErpPayment"}
    fields, keys, values = {}, {}, {}
    for m, body in call_blocks(text, r"model\.persistence\(\s*(\w+)\.class\s*,"):
        cls = m.group(1)
        fields[cls] = [pascal(g) for g in need(re.findall(r"p\.property\(\w+::(\w+)\)", body), f"ERP mapped properties for {cls}")]
        key = re.search(r"p\.hasKey\(\w+::(\w+)\)", body)
        keys[cls] = pascal(key.group(1)) if key else fields[cls][0]
        columns = {c: pascal(g) for g, c in re.findall(r'p\.property\(\w+::(\w+)\)\.hasColumnName\("(\w+)"\)', body)}
        for col, vals in re.findall(r'p\.hasCheck\("\w+",\s*"(\w+) IN \(([^)]*)\)"\)', body):
            if col in columns:
                values.setdefault(cls, {})[columns[col]] = re.findall(r"'([^']+)'", vals)
    internal = {}
    for cls, getter in re.findall(r"f\.exclude\((\w+)::(\w+)\)", text):
        internal.setdefault(cls, set()).add(pascal(getter))
    # Orchestrator grants are the readable boundary; admin-only grants do not widen this vocabulary.
    grant = re.search(r'grantReads\(auth\.role\("erp-orchestrator"\),\s*false,\s*(.*?)\);', text, re.S)
    if not grant:
        fail("ERP model has no erp-orchestrator read grant")
    readable_types = set(re.findall(r"(\w+)\.class", grant.group(1)))
    known = {m["name"] for m in doc["models"]}
    out = []
    for model in doc["models"]:
        name = model["name"]
        if name not in types:
            fail(f"ERP YAML model {name} has no host type mapping")
        cls = types[name]
        if cls not in fields:
            fail(f"ERP YAML model {name} has no persistence block for {cls}")
        aliases, relationships = yaml_semantics(model)
        for rel in relationships:
            if rel["target"] not in known:
                fail(f"ERP YAML relationship {name}.{rel['name']} targets unknown model {rel['target']}")
        inn = internal.get(cls, set()) if cls in readable_types else set()
        readable = cls in readable_types
        key = keys[cls]
        out.append(entity(name, aliases, key, [f for f in fields[cls] if f not in inn] if readable else [],
                          inn, relationships, readable=readable, values=values.get(cls)))
    return {
        "schema": SCHEMA, "domain": "erp", "tenantField": "TenantId",
        "generatedFrom": [ERP_YAML.relative_to(ROOT).as_posix(), ERP_MODEL.relative_to(ROOT).as_posix()],
        "entities": sorted(out, key=lambda x: x["name"]),
    }

def validate_composition(vocabs):
    comp = json.loads(COMPOSITION.read_text(encoding="utf-8"))
    problems = []

    def ent(domain, name, what):
        v = vocabs.get(domain)
        if v is None:
            problems.append(f"{what}: unknown domain {domain!r}")
            return None
        for e in v["entities"]:
            if e["name"] == name:
                return e
        problems.append(f"{what}: {domain}.{name} is not in the {domain} vocabulary")
        return None

    def check_fields(domain, name, names, what):
        e = ent(domain, name, what)
        if e:
            for f in names:
                if f not in e["fields"]:
                    problems.append(f"{what}: {domain}.{name}.{f} is not a readable field")
        return e

    links = {l["name"]: l for l in comp["links"]}
    for l in comp["links"]:
        for side in ("from", "to"):
            check_fields(l[side]["domain"], l[side]["entity"], [l[side]["field"]], f"link {l['name']}")
        a, b = l["from"], l["to"]
        if a["domain"] == b["domain"]:
            source = ent(a["domain"], a["entity"], f"link {l['name']}")
            if source and b["entity"] not in [r["target"] for r in source["relationships"]]:
                problems.append(f"link {l['name']}: the {a['domain']} model declares no relationship "
                                f"{a['entity']} -> {b['entity']}")
    for c in comp["concepts"]:
        what = f"concept {c['name']}"
        sub = c["subject"]
        check_fields(sub["domain"], sub["entity"], [sub["field"], sub["selectedBy"]], what + " subject")
        ids = {}
        if not c["anchors"]:
            problems.append(f"{what}: needs at least one anchor")
        if not 1 <= len(c["fragments"]) <= MAX_FRAGMENTS:
            problems.append(f"{what}: needs 1 to {MAX_FRAGMENTS} fragments")
        for a in c["anchors"]:
            check_fields(a["domain"], a["entity"], a.get("orFields", []), what + " anchor")
        for fr in c["fragments"]:
            fw = f"{what} fragment {fr['id']}"
            if fr["id"] in ids:
                problems.append(f"{fw}: duplicate id")
            e = check_fields(fr["domain"], fr["entity"], fr["select"], fw)
            for a in fr.get("after", []):
                if a not in ids:
                    problems.append(f"{fw}: after {a!r} must precede it")
            first = not ids
            ids[fr["id"]] = fr
            if first and (fr.get("link") or (fr["domain"], fr["entity"]) != (sub["domain"], sub["entity"])):
                problems.append(f"{fw}: the first fragment must read the concept subject")
            elif not first and not fr.get("link"):
                problems.append(f"{fw}: needs a link")
            if fr.get("link"):
                l = links.get(fr["link"])
                if l is None:
                    problems.append(f"{fw}: unknown link {fr['link']}")
                elif (l["to"]["domain"], l["to"]["entity"]) != (fr["domain"], fr["entity"]):
                    problems.append(f"{fw}: link {fr['link']} does not end at {fr['domain']}.{fr['entity']}")
                else:
                    parent = ids.get((fr.get("after") or [None])[0])
                    if parent is None:
                        problems.append(f"{fw}: a linked fragment needs a parent in 'after'")
                    else:
                        if (parent["domain"], parent["entity"]) != (l["from"]["domain"], l["from"]["entity"]):
                            problems.append(f"{fw}: link {fr['link']} does not start at parent {parent['id']}")
                        if l["from"]["field"] not in parent["select"]:
                            problems.append(f"{fw}: parent {parent['id']} does not select {l['from']['field']}")
                        if fr.get("bind") not in ("single", "first", "map"):
                            problems.append(f"{fw}: bind must be single, first or map")
                        if fr.get("bind") == "map" and parent.get("take", 100) > MAX_LIST_VALUES:
                            problems.append(f"{fw}: parent {parent['id']} may return more than "
                                            f"{MAX_LIST_VALUES} rows, the list filter limit")
            if e:
                for f, v in fr.get("filters", {}).items():
                    if f not in e["fields"]:
                        problems.append(f"{fw}: filter field {f} is not readable")
                    dom = e["values"].get(f)
                    if dom is not None and v not in dom:
                        problems.append(f"{fw}: filter value {v!r} is not in {f}'s value domain {dom}")
    return comp, problems


def render(doc):
    return json.dumps(doc, indent=2, ensure_ascii=False) + "\n"


def main():
    write = "--write" in sys.argv[1:]
    generators = {"crm": crm_vocabulary, "erp": erp_vocabulary}
    registry = {d["name"]: d for d in json.loads(COMPOSITION.read_text(encoding="utf-8"))["domains"]}
    unknown = sorted(set(registry) ^ set(generators))
    if unknown:
        fail(f"registered domains and vocabulary generators differ: {unknown}")
    vocabs = {name: generators[name]() for name in registry}
    bad = False
    for dom, doc in vocabs.items():
        path = OUT / registry[dom]["vocabulary"]
        text = render(doc)
        if write:
            path.write_text(text, encoding="utf-8")
            print(f"wrote {path.relative_to(ROOT)}")
        elif not path.exists() or path.read_text(encoding="utf-8") != text:
            print(f"DRIFT {path.relative_to(ROOT)}: run python3 scripts/semantic-vocabulary.py --write")
            bad = True
        else:
            print(f"ok    {path.relative_to(ROOT)}")
    comp, problems = validate_composition(vocabs)
    for p in problems:
        print(f"COMPOSITION {p}")
    bad = bad or bool(problems)
    if not problems:
        print(f"ok    {COMPOSITION.relative_to(ROOT)} ({len(comp['concepts'])} concept(s), {len(comp['links'])} link(s))")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
