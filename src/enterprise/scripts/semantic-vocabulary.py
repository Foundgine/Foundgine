#!/usr/bin/env python3
"""Publish each domain's semantic vocabulary from that domain's own Foundgine model declaration, and check the
orchestration composition against both.

  python3 scripts/semantic-vocabulary.py            check (exit 1 on drift or a dangling composition reference)
  python3 scripts/semantic-vocabulary.py --write    regenerate contracts/semantic/{crm,erp}.vocabulary.v1.json

Sources (the generated JSON is never edited by hand):
  ERP  ErpFoundgineModel.java   entity names, aliases, relationships + cardinality, mapped properties, keys,
                                status value domains (CHECK ... IN (...)), fields excluded from non-admin roles
  CRM  CrmModel.cs              entity names, aliases, relationships, mapped properties (Persistence<T>)
       Models.cs                relationship cardinality (collection property => MANY)
       CrmAuthorizationConfiguration.cs
                                the crm-orchestrator role's fluent grants: readable entities, fields excluded
                                (the CRM field boundary; CrmOpenIntentBoundary derives the same from it at runtime)

Hand-written, orchestration-owned: contracts/semantic/composition.v1.json. It declares only references (which fields
link two domains, which entity/fields each plan fragment reads, which filter values are used). It defines no entity,
field or value. This script fails if any reference is missing from the generated vocabularies.

The fluent declarations are read as text; Foundgine is not executed. Standard library only.
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
ERP_MODEL = ROOT / "erp/src/main/java/com/enterprise/erp/foundgine/ErpFoundgineModel.java"
CRM_MODEL = ROOT / "crm/src/Crm.Api/Domain/CrmModel.cs"
CRM_TYPES = ROOT / "crm/src/Crm.Api/Domain/Models.cs"
CRM_AUTH = ROOT / "crm/src/Crm.Api/Domain/CrmAuthorizationConfiguration.cs"
OUT = ROOT / "contracts/semantic"
COMPOSITION = OUT / "composition.v1.json"
SCHEMA = "foundgine.semantic-vocabulary.v1"
MAX_LIST_VALUES = 50  # ErpIntentSpec.MAX_IN / CrmIntentSpec.MaxIn
MAX_FRAGMENTS = 8     # IntentStitcher.MAX_FRAGMENTS


def fail(msg):
    raise SystemExit(f"semantic-vocabulary: {msg}")


def need(found, what):
    if not found:
        fail(f"found no {what}; the declaration style changed, update this script")
    return found


def read(path):
    return path.read_text(encoding="utf-8").replace("\r\n", "\n")


def strip_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"(?m)(?<![:\"])//.*$", "", text)


def call_blocks(text, opener):
    """Yield (match, body) for every `opener ... (` call, body being the balanced text inside the parentheses."""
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
        "name": name,
        "readable": readable,
        "key": key,
        "aliases": sorted(({"alias": a, "weight": w} for a, w in aliases), key=lambda x: x["alias"]),
        "fields": sorted(fields),
        "internalFields": sorted(internal),
        "relationships": sorted(relationships, key=lambda r: r["name"]),
        "values": {k: v for k, v in sorted((values or {}).items())},
    }


def erp_vocabulary():
    text = strip_comments(read(ERP_MODEL))
    sem, entities = {}, {}
    for m, body in call_blocks(text, r"model\.semantic\(\s*(\w+)\.class\s*,"):
        cls = m.group(1)
        name = need(re.search(r's\.toEntity\("(\w+)"\)', body), f"toEntity for {cls}").group(1)
        sem[cls] = name
        entities[name] = {
            "aliases": [(a, int(w)) for a, w in re.findall(r's\.hasAlias\("([^"]+)",\s*(\d+)\)', body)],
            "rel": [(n, t, "ONE" if kind == "One" else "MANY")
                    for kind, n, t in re.findall(r's\.has(One|Many)\("(\w+)",\s*(\w+)\.class\)', body)],
        }
    need(entities, "model.semantic(...) blocks in ErpFoundgineModel")
    fields, keys, values = {}, {}, {}
    for m, body in call_blocks(text, r"model\.persistence\(\s*(\w+)\.class\s*,"):
        cls = m.group(1)
        got = re.findall(r"p\.property\(\w+::(\w+)\)", body)
        fields[cls] = [pascal(g) for g in need(got, f"properties for {cls}")]
        keys[cls] = pascal(need(re.search(r"p\.hasKey\(\w+::(\w+)\)", body), f"key for {cls}").group(1))
        columns = {c: pascal(g) for g, c in
                   re.findall(r'p\.property\(\w+::(\w+)\)\.hasColumnName\("(\w+)"\)', body)}
        for col, vals in re.findall(r'p\.hasCheck\("\w+",\s*"(\w+) IN \(([^)]*)\)"\)', body):
            if col in columns:
                values.setdefault(cls, {})[columns[col]] = re.findall(r"'([^']+)'", vals)
    internal = {}
    for cls, getter in re.findall(r"f\.exclude\((\w+)::(\w+)\)", text):
        internal.setdefault(cls, set()).add(pascal(getter))
    out = []
    for cls, name in sem.items():
        e = entities[name]
        rels = []
        for rname, target, card in e["rel"]:
            if target not in sem:
                fail(f"ERP relationship {name}.{rname} targets {target}, which has no semantic block")
            rels.append({"name": rname, "target": sem[target], "cardinality": card})
        if cls not in fields:
            fail(f"ERP entity {name} has no persistence block, so its fields are unknown")
        inn = internal.get(cls, set())
        readable = [f for f in fields[cls] if f not in inn]
        out.append(entity(name, e["aliases"], keys[cls], readable, inn, rels, values=values.get(cls)))
    return {
        "schema": SCHEMA, "domain": "erp", "tenantField": "TenantId",
        "generatedFrom": [ERP_MODEL.relative_to(ROOT).as_posix()],
        "entities": sorted(out, key=lambda x: x["name"]),
    }


def crm_vocabulary():
    model = strip_comments(read(CRM_MODEL))
    types = strip_comments(read(CRM_TYPES))
    auth = strip_comments(read(CRM_AUTH))

    collections, cur = {}, None
    for line in types.split("\n"):
        t = re.search(r"public\s+(?:sealed\s+)?(?:record|class)\s+(\w+)", line)
        if t:
            cur = t.group(1)
        c = re.search(r"public\s+(?:IReadOnlyList|IList|List|ICollection)<(\w+)>\s+(\w+)\s*\{", line)
        if c and cur:
            collections[(cur, c.group(2))] = c.group(1)

    # Persistence<T> blocks: every mapped member of an entity.
    mapped, keys = {}, {}
    for m, b in call_blocks(model, r"model\.Persistence<(\w+)>\("):
        declared = re.search(r"HasKey\(x\s*=>\s*x\.(\w+)\)", b)
        keys[m.group(1)] = declared.group(1) if declared else "Id"
        mapped[m.group(1)] = need(re.findall(r"p\.Property\(x\s*=>\s*x\.(\w+)\)", b), f"properties for {m.group(1)}")

    # The orchestrator role's fluent grants. Exactly one role is declared; anything else would be silently misread here.
    if len(re.findall(r"\.Role\(", auth)) != 1 or "CrmRoles.Orchestrator" not in auth:
        fail("CrmAuthorizationConfiguration must declare exactly one role, CrmRoles.Orchestrator; update this script")
    granted = need(re.findall(r"\.Read<(\w+)>\(", auth), "Read<T> grants in CrmAuthorizationConfiguration")
    excluded = {}
    for ent, args in re.findall(r"\.Fields<(\w+)>\(f\s*=>\s*f\.Exclude\((.*?)\)\)\s*(?=[;)\n.])", auth, re.S):
        excluded.setdefault(ent, set()).update(re.findall(r"x\s*=>\s*x\.(\w+)", args))
    for ent in list(excluded) + granted:
        if ent not in mapped:
            fail(f"CrmAuthorizationConfiguration names {ent}, which has no Persistence<{ent}> block in CrmModel")
    for ent, names in excluded.items():
        if ent not in granted:
            fail(f"CrmAuthorizationConfiguration narrows fields of {ent} but grants no read on it")
        for n in names - set(mapped[ent]):
            fail(f"CrmAuthorizationConfiguration excludes {ent}.{n}, which is not a mapped member")

    ents = {}
    for m, b in call_blocks(model, r"model\.Semantic<(\w+)>\("):
        typ = m.group(1)
        te = re.search(r'ToEntity\("(\w+)"\)', b)
        rels = []
        for member, target in re.findall(r"HasRelationship\(x\s*=>\s*x\.(\w+)\)\s*\.To<(\w+)>\(\)", b):
            if collections.get((typ, member)) != target:
                fail(f"CRM {typ}.{member} is not a collection of {target} in Models.cs; cardinality unknown")
            rels.append({"name": member, "target": target, "cardinality": "MANY"})
        ents[typ] = {"name": te.group(1) if te else typ,
                     "aliases": [(a, int(w)) for a, w in re.findall(r'HasAlias\("([^"]+)",\s*(\d+)\)', b)],
                     "rels": rels}
    need(ents, "model.Semantic<...> blocks in CrmModel")
    for typ in list(ents):
        for r in ents[typ]["rels"]:
            ents.setdefault(r["target"], {"name": r["target"], "aliases": [], "rels": []})
    names = {t: e["name"] for t, e in ents.items()}
    for ent in granted:
        if ent not in names:
            fail(f"CrmAuthorizationConfiguration grants {ent}, which is not in the CRM semantic model")
    out = []
    for typ, e in ents.items():
        rels = [dict(r, target=names[r["target"]]) for r in e["rels"]]
        if typ in granted:
            inn = excluded.get(typ, set())
            fields = [f for f in mapped[typ] if f not in inn]
        else:
            inn, fields = set(), []
        out.append(entity(e["name"], e["aliases"], keys.get(typ, "Id"), fields, inn, rels, readable=typ in granted))
    return {
        "schema": SCHEMA, "domain": "crm", "tenantField": "TenantId",
        "generatedFrom": [p.relative_to(ROOT).as_posix() for p in (CRM_MODEL, CRM_TYPES, CRM_AUTH)],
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
